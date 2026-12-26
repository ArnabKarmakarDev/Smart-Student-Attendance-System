package com.arnab.studentattendance;

import android.content.Context;
import android.graphics.*;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.*;

import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.DataType;

import java.io.*;
import java.nio.*;
import java.util.*;

public class FaceEngine {

    private final Interpreter model;
    private final ByteBuffer weights;

    private final FaceDetector detector = FaceDetection.getClient(
            new FaceDetectorOptions.Builder()

                    .setPerformanceMode(
                            FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)

                    .setLandmarkMode(
                            FaceDetectorOptions.LANDMARK_MODE_ALL)

                    .setContourMode(
                            FaceDetectorOptions.CONTOUR_MODE_NONE)

                    .setMinFaceSize(0.055f)

                    .build());

    public FaceEngine(Context context) throws Exception {

        byte[] data;

        try (InputStream input = context.getAssets()
                .open("intel0095_float32.tflite");

             ByteArrayOutputStream output =
                     new ByteArrayOutputStream()) {

            byte[] buffer = new byte[8192];

            int length;

            while ((length = input.read(buffer)) != -1)
                output.write(buffer, 0, length);

            data = output.toByteArray();
        }

        weights = ByteBuffer.allocateDirect(data.length)
                .order(ByteOrder.nativeOrder());

        weights.put(data);
        weights.rewind();

        model = new Interpreter(weights);

        if (!Arrays.equals(model.getInputTensor(0).shape(),
                new int[]{1, 128, 128, 3})

                || !Arrays.equals(model.getOutputTensor(0).shape(),
                new int[]{1, 256})

                || model.getInputTensor(0).dataType() != DataType.FLOAT32

                || model.getOutputTensor(0).dataType() != DataType.FLOAT32) {

            model.close();
            detector.close();

            throw new IllegalArgumentException("Incorrect AI model");
        }
    }

    public List<Face> detect(Bitmap image) throws Exception {

        List<Face> faces = new ArrayList<>(
                Tasks.await(detector.process(
                        InputImage.fromBitmap(image, 0))));

        faces.sort(Comparator.comparingInt(
                f -> f.getBoundingBox().centerX()));

        return faces;
    }

    public float[] encode(Bitmap image, Face face) {

        if (face.getBoundingBox().width() < 100
                || face.getBoundingBox().height() < 100
                || Math.abs(face.getHeadEulerAngleY()) > 25
                || Math.abs(face.getHeadEulerAngleX()) > 25)
            return null;

        FaceLandmark left =
                face.getLandmark(FaceLandmark.LEFT_EYE);

        FaceLandmark right =
                face.getLandmark(FaceLandmark.RIGHT_EYE);

        if (left == null || right == null)
            return null;

        PointF a = left.getPosition();
        PointF b = right.getPosition();

        if (a.x > b.x) {

            PointF temp = a;
            a = b;
            b = temp;
        }

        Matrix matrix = new Matrix();

        if (!matrix.setPolyToPoly(
                new float[]{a.x, a.y, b.x, b.y}, 0,
                new float[]{42.24f, 49.92f, 85.76f, 49.92f},
                0, 2))
            return null;

        Bitmap crop = Bitmap.createBitmap(
                128, 128, Bitmap.Config.ARGB_8888);

        Canvas canvas = new Canvas(crop);

        canvas.drawColor(Color.GRAY);

        canvas.drawBitmap(image, matrix,
                new Paint(Paint.FILTER_BITMAP_FLAG));

        int[] pixels = new int[128 * 128];

        crop.getPixels(pixels, 0, 128, 0, 0, 128, 128);

        crop.recycle();

        ByteBuffer input = ByteBuffer
                .allocateDirect(128 * 128 * 3 * 4)
                .order(ByteOrder.nativeOrder());

        for (int pixel : pixels) {

            input.putFloat(
                    (Color.red(pixel) - 127.5f) / 127.5f);

            input.putFloat(
                    (Color.green(pixel) - 127.5f) / 127.5f);

            input.putFloat(
                    (Color.blue(pixel) - 127.5f) / 127.5f);
        }

        input.rewind();

        float[][] output = new float[1][256];

        model.run(input, output);

        double norm = 0;

        for (float value : output[0]) {

            if (!Float.isFinite(value))
                return null;

            norm += (double) value * value;
        }

        return norm > 0 ? output[0] : null;
    }

    private double cosine(float[] a, float[] b) {

        if (a == null || b == null || a.length != b.length)
            return -1;

        double dot = 0, aa = 0, bb = 0;

        for (int i = 0; i < a.length; i++) {

            dot += (double) a[i] * b[i];

            aa += (double) a[i] * a[i];

            bb += (double) b[i] * b[i];
        }

        return aa == 0 || bb == 0
                ? -1 : dot / Math.sqrt(aa * bb);
    }

    public String match(float[] face,
                        Map<String, List<float[]>> roster) {

        String id = null;

        double best = -1, second = -1;

        for (Map.Entry<String, List<float[]>> entry :
                roster.entrySet()) {

            double score = -1;

            for (float[] sample : entry.getValue())
                score = Math.max(score, cosine(face, sample));

            if (score > best) {

                second = best;
                best = score;
                id = entry.getKey();

            } else {

                second = Math.max(second, score);
            }
        }

        return best >= 0.76 && best - second >= 0.08
                ? id : null;
    }

    public Bitmap drawResult(
            Bitmap image, List<Face> faces, List<String> matches) {

        Bitmap result = image.copy(
                Bitmap.Config.ARGB_8888, true);

        Canvas canvas = new Canvas(result);

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        float unit = Math.max(image.getWidth() / 300f, 2);

        for (int i = 0; i < faces.size(); i++) {

            Rect r = faces.get(i).getBoundingBox();

            paint.setColor(matches.get(i) == null
                    ? Color.YELLOW : Color.GREEN);

            paint.setStrokeWidth(unit * 1.5f);
            paint.setStyle(Paint.Style.STROKE);

            canvas.drawRect(r, paint);

            paint.setStyle(Paint.Style.FILL);

            paint.setTextSize(unit * 6);

            canvas.drawText("Face " + (i + 1),
                    r.left, Math.max(unit * 7, r.top - unit), paint);
        }

        paint.setStyle(Paint.Style.FILL);

        paint.setColor(0xAA000000);

        canvas.drawRect(0, result.getHeight() - unit * 9,
                result.getWidth(), result.getHeight(), paint);

        paint.setColor(Color.WHITE);

        paint.setTextSize(unit * 4.5f);

        canvas.drawText(
                "Developed by Arnab Karmakar",
                unit * 2, result.getHeight() - unit * 3, paint);

        return result;
    }

    public void close() {

        detector.close();

        model.close();
    }
}