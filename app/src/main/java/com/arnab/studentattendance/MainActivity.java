package com.arnab.studentattendance;

import android.Manifest;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.exifinterface.media.ExifInterface;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.face.Face;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class MainActivity extends ComponentActivity {

    private LinearLayout content;

    private TextView status;

    private PreviewView preview;

    private ProcessCameraProvider cameraProvider;

    private ImageCapture imageCapture;

    private CloudStore store;

    private FaceEngine engine;

    private Bitmap displayedPhoto;

    private ImageView displayedView;

    private final ExecutorService worker =
            Executors.newSingleThreadExecutor();

    private ActivityResultLauncher<String> permissionLauncher;
    private ActivityResultLauncher<String> exportLauncher;

    private boolean teacher = false;
    private boolean busy = false;
    private boolean destroyed = false;

    private int cameraToken = 0;

    private String pendingCsv;

    private static final String ALL = "All classrooms";

    private static final int GREEN = Color.rgb(22, 122, 101);

    interface Job<T> {
        T execute() throws Exception;
    }

    interface PhotoJob<T> {

        T execute(Bitmap photo, List<Face> faces)
                throws Exception;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {

        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_main);

        content = findViewById(R.id.content);

        store = new CloudStore(this);

        File[] files = getCacheDir().listFiles();

        if (files != null) {

            for (File f : files) {

                if (f.getName().startsWith("classframe_"))
                    f.delete();
            }
        }

        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),

                granted -> {

                    if (granted && teacher && preview != null)
                        startCamera();

                    else if (!granted)
                        message("Camera permission denied");
                });

        exportLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("text/csv"),

                uri -> {

                    if (teacher && uri != null && pendingCsv != null) {

                        try (OutputStream out =
                                     getContentResolver()
                                             .openOutputStream(uri)) {

                            if (out == null)
                                throw new IOException("Unable to open file");

                            out.write(pendingCsv.getBytes(
                                    StandardCharsets.UTF_8));

                            message("Report exported successfully");

                        } catch (Exception e) {

                            message("Export failed");
                        }
                    }

                    pendingCsv = null;
                });

        showLogin();
    }

    private int dp(int value) {

        return Math.round(value *
                getResources().getDisplayMetrics().density);
    }

    private String today() {

        return new SimpleDateFormat(
                "yyyy-MM-dd", Locale.US).format(new Date());
    }

    private String now() {

        return new SimpleDateFormat(
                "HH:mm:ss", Locale.US).format(new Date());
    }

    private void message(String text) {

        if (!destroyed)
            Toast.makeText(this, text,
                    Toast.LENGTH_LONG).show();
    }

    private void add(View view) {

        LinearLayout.LayoutParams layout =
                new LinearLayout.LayoutParams(
                        -1, -2);

        layout.setMargins(0, dp(6), 0, dp(6));

        content.addView(view, layout);
    }

    private TextView label(String text, int size) {

        TextView view = new TextView(this);

        view.setText(text);

        view.setTextSize(size);

        view.setTextColor(Color.rgb(35, 49, 58));

        view.setPadding(0, dp(5), 0, dp(5));

        add(view);

        return view;
    }

    private Button button(String name, Runnable action) {

        Button button = new Button(this);

        button.setText(name);

        button.setAllCaps(false);

        button.setTextColor(Color.WHITE);

        button.setBackgroundTintList(
                android.content.res.ColorStateList
                        .valueOf(GREEN));

        button.setOnClickListener(v -> {

            if (!busy && !destroyed)
                action.run();
        });

        add(button);

        return button;
    }

    private EditText field(String hint, int type) {

        EditText field = new EditText(this);

        field.setHint(hint);

        field.setSingleLine(true);

        field.setInputType(type);

        add(field);

        return field;
    }

    private String value(EditText input) {

        return input.getText().toString().trim();
    }

    private void page(String heading) {

        stopCamera();

        if (displayedView != null)
            displayedView.setImageDrawable(null);

        displayedView = null;

        if (displayedPhoto != null) {

            displayedPhoto.recycle();

            displayedPhoto = null;
        }

        content.removeAllViews();

        TextView logo = label("ClassFrame", 32);

        logo.setTextColor(GREEN);

        logo.setGravity(Gravity.CENTER);

        logo.setTypeface(Typeface.DEFAULT_BOLD);

        TextView title = label(heading, 20);

        title.setGravity(Gravity.CENTER);

        title.setTypeface(Typeface.DEFAULT_BOLD);

        status = label("", 14);
    }

    private void setBusy(boolean state) {

        busy = state;

        if (status != null)
            status.setText(state ? "Please wait..." : "");
    }

    private <T> void runJob(Job<T> job, Consumer<T> success) {

        if (busy || destroyed)
            return;

        setBusy(true);

        worker.execute(() -> {

            try {

                T result = job.execute();

                runOnUiThread(() -> {

                    if (destroyed)
                        return;

                    setBusy(false);

                    success.accept(result);
                });

            } catch (Exception e) {

                runOnUiThread(() -> {

                    if (destroyed)
                        return;

                    setBusy(false);

                    status.setText("Error: " + e.getMessage());
                });
            }
        });
    }

    // LOGIN SCREEN

    private void showLogin() {

        teacher = false;

        pendingCsv = null;

        store.logout();

        page("Smart Student Attendance System");

        button("Teacher Login", () -> loginForm(true));

        button("Student Login", () -> loginForm(false));

        label("Only registered users can access attendance.", 14);
    }

    private void loginForm(boolean teacherLogin) {

        page(teacherLogin ? "Teacher Login" : "Student Login");

        EditText account = field(
                teacherLogin ? "Teacher Email" : "Roll Number",

                teacherLogin
                        ? android.text.InputType.TYPE_CLASS_TEXT
                          | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS

                        : android.text.InputType.TYPE_CLASS_TEXT);

        EditText password = field(
                teacherLogin ? "Password" : "Registration Login Code",

                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);

        button("Login", () -> {

            String login = value(account);

            String secret = password.getText().toString();

            if (login.isEmpty() || secret.isEmpty()) {

                message("Enter login details");

                return;
            }

            if (teacherLogin) {

                runJob(() -> {

                    store.loginTeacher(login, secret);

                    return true;

                }, result -> {

                    teacher = true;

                    teacherHome();
                });

            } else {

                runJob(() -> {

                    try {

                        CloudStore.Student student =
                                store.loginStudent(login, secret);

                        return new StudentView(
                                student, store.myAttendance());

                    } catch (Exception e) {

                        store.logout();

                        throw e;
                    }

                }, result -> {

                    teacher = false;

                    studentScreen(result, today());
                });
            }
        });

        button("Back", this::showLogin);
    }

    // TEACHER DASHBOARD

    private void teacherHome() {

        if (!teacher)
            return;

        page("Teacher Dashboard");

        button("Register Student", this::registerPage);

        button("Scan Classroom", () ->
                runJob(store::students, this::scanPage));

        button("Attendance Report", () ->
                teacherReport(today()));

        button("Logout", this::showLogin);
    }

    // STUDENT REGISTRATION

    private void registerPage() {

        if (!teacher)
            return;

        page("Register Student");

        EditText roll = field("Roll Number", 1);

        EditText name = field("Student Name", 1);

        EditText department = field("Department", 1);

        EditText className = field("Class Name", 1);

        EditText section = field("Section", 1);

        EditText[] details = {
                roll, name, department, className, section
        };

        CheckBox consent = new CheckBox(this);

        consent.setText(
                "Student agrees to biometric face enrollment");

        add(consent);

        List<float[]> samples = new ArrayList<>();

        cameraView();

        TextView count = label("Face samples: 0/3", 16);

        button("Capture Face Sample", () -> {

            for (EditText input : details) {

                if (value(input).isEmpty()) {

                    message("Enter all student details");

                    return;
                }
            }

            if (!consent.isChecked()) {

                message("Student consent is required");

                return;
            }

            if (samples.size() >= 3) {

                message("Three samples completed");

                return;
            }

            takePhoto((photo, faces) -> {

                if (faces.size() != 1)

                    throw new IllegalArgumentException(
                            "Exactly one face required");

                float[] feature = engine.encode(photo, faces.get(0));

                if (feature == null)

                    throw new IllegalArgumentException(
                            "Move closer and look straight");

                return feature;

            }, feature -> {

                samples.add(feature);

                count.setText(
                        "Face samples: " + samples.size() + "/3");

                for (EditText input : details)
                    input.setEnabled(false);

                consent.setEnabled(false);
            });
        });

        button("Save Student & Generate Login Code", () -> {

            for (EditText input : details) {

                if (value(input).isEmpty()) {

                    message("Complete all student details");

                    return;
                }
            }

            if (samples.size() != 3 || !consent.isChecked()) {

                message("Capture three samples and confirm consent");

                return;
            }

            String r = value(roll);
            String n = value(name);
            String d = value(department);
            String c = value(className);
            String s = value(section);

            List<float[]> savedSamples = new ArrayList<>(samples);

            runJob(() -> store.registerStudent(
                            r, n, d, c, s, savedSamples),

                    code -> {

                        stopCamera();

                        new AlertDialog.Builder(this)

                                .setTitle("Student Registered")

                                .setMessage(
                                        "Student: " + n +
                                                "\nRoll: " + r +
                                                "\n\nPrivate login code:\n" + code +
                                                "\n\nShare this code only with the student.")

                                .setCancelable(false)

                                .setPositiveButton(
                                        "Done", (dialog, which) ->
                                                teacherHome())

                                .show();
                    });
        });

        button("Back", this::teacherHome);
    }

    // CLASSROOM SELECTOR

    private Spinner groupSpinner(
            List<CloudStore.Student> students) {

        Set<String> groups = new LinkedHashSet<>();

        groups.add(ALL);

        for (CloudStore.Student student : students)
            groups.add(student.group());

        Spinner spinner = new Spinner(this);

        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                new ArrayList<>(groups));

        adapter.setDropDownViewResource(
                android.R.layout.simple_spinner_dropdown_item);

        spinner.setAdapter(adapter);

        add(spinner);

        return spinner;
    }

    private boolean inGroup(CloudStore.Student student,
                            String group) {

        return ALL.equals(group)
                || student.group().equals(group);
    }

    // MULTIPLE FACE SCANNING

    private static class ScanResult {

        Bitmap photo;

        List<String> matches;

        List<CloudStore.Student> students;

        String day, time;

        ScanResult(Bitmap photo,
                   List<String> matches,
                   List<CloudStore.Student> students,
                   String day, String time) {

            this.photo = photo;
            this.matches = matches;
            this.students = students;
            this.day = day;
            this.time = time;
        }
    }

    private void scanPage(List<CloudStore.Student> students) {

        if (!teacher)
            return;

        page("Scan Classroom");

        label("Select department / class / section", 15);

        Spinner group = groupSpinner(students);

        cameraView();

        button("Capture Classroom", () -> {

            String selected = group.getSelectedItem().toString();

            List<CloudStore.Student> roster = new ArrayList<>();

            Set<String> ids = new HashSet<>();

            for (CloudStore.Student student : students) {

                if (inGroup(student, selected)) {

                    roster.add(student);

                    ids.add(student.uid);
                }
            }

            if (roster.isEmpty()) {

                message("No registered students in this classroom");

                return;
            }

            String day = today();

            String time = now();

            takePhoto((photo, faces) -> {

                Map<String, List<float[]>> templates =
                        store.templates(ids);

                List<String> matches = new ArrayList<>();

                for (Face face : faces) {

                    matches.add(engine.match(
                            engine.encode(photo, face),
                            templates));
                }

                Map<String, Integer> counts = new HashMap<>();

                for (String id : matches) {

                    if (id != null)

                        counts.put(id,
                                counts.getOrDefault(id, 0) + 1);
                }

                for (int i = 0; i < matches.size(); i++) {

                    String id = matches.get(i);

                    if (id != null && counts.get(id) > 1)
                        matches.set(i, null);
                }

                Bitmap marked =
                        engine.drawResult(photo, faces, matches);

                return new ScanResult(
                        marked, matches, roster, day, time);

            }, this::reviewPage);
        });

        button("Back", this::teacherHome);
    }

    // CONFIRM RECOGNIZED STUDENTS

    private void reviewPage(ScanResult result) {

        if (!teacher) {

            result.photo.recycle();

            return;
        }

        page("Review Attendance");

        displayedPhoto = result.photo;

        displayedView = new ImageView(this);

        displayedView.setAdjustViewBounds(true);

        displayedView.setImageBitmap(displayedPhoto);

        add(displayedView);

        label("Detected faces: " + result.matches.size(), 18);

        label("Verify each student before saving attendance.", 14);

        List<String> names = new ArrayList<>();

        names.add("Unknown / Skip");

        for (CloudStore.Student student : result.students)
            names.add(student.toString());

        List<Spinner> choices = new ArrayList<>();

        for (int i = 0; i < result.matches.size(); i++) {

            label("Face " + (i + 1), 16);

            Spinner choice = new Spinner(this);

            ArrayAdapter<String> adapter = new ArrayAdapter<>(
                    this,
                    android.R.layout.simple_spinner_item,
                    names);

            adapter.setDropDownViewResource(
                    android.R.layout.simple_spinner_dropdown_item);

            choice.setAdapter(adapter);

            String match = result.matches.get(i);

            for (int j = 0; j < result.students.size(); j++) {

                if (result.students.get(j).uid.equals(match)) {

                    choice.setSelection(j + 1);

                    break;
                }
            }

            add(choice);

            choices.add(choice);
        }

        button("Confirm & Save Attendance", () -> {

            Set<String> confirmed = new HashSet<>();

            for (Spinner choice : choices) {

                int position = choice.getSelectedItemPosition();

                if (position > 0) {

                    String id = result.students.get(position - 1).uid;

                    if (!confirmed.add(id)) {

                        message("Same student selected twice");

                        return;
                    }
                }
            }

            if (confirmed.isEmpty()) {

                message("No confirmed students");

                return;
            }

            new AlertDialog.Builder(this)

                    .setTitle("Confirm Attendance")

                    .setMessage("Mark " + confirmed.size()
                            + " students present?")

                    .setNegativeButton("Cancel", null)

                    .setPositiveButton("Save", (dialog, which) ->

                            runJob(() -> store.markAttendance(
                                            confirmed,
                                            result.day,
                                            result.time),

                                    count -> {

                                        message(count +
                                                " new attendance records saved");

                                        teacherReport(result.day);
                                    }))

                    .show();
        });

        button("Scan Again", () ->
                runJob(store::students, this::scanPage));

        button("Back", this::teacherHome);
    }

    // TEACHER ATTENDANCE HISTORY

    private static class Report {

        List<CloudStore.Student> students;

        Map<String, String> attendance;

        Report(List<CloudStore.Student> students,
               Map<String, String> attendance) {

            this.students = students;

            this.attendance = attendance;
        }
    }

    private void teacherReport(String day) {

        if (!teacher)
            return;

        runJob(() -> new Report(
                        store.students(),
                        store.teacherAttendance(day)),

                report -> {

                    page("Attendance Report");

                    label("Date: " + day, 18);

                    Spinner group = groupSpinner(report.students);

                    TextView records = label("", 16);

                    Runnable render = () -> {

                        String selected =
                                group.getSelectedItem().toString();

                        StringBuilder text = new StringBuilder();

                        int total = 0;
                        int present = 0;

                        for (CloudStore.Student s : report.students) {

                            if (!inGroup(s, selected))
                                continue;

                            total++;

                            String time = report.attendance.get(s.uid);

                            if (time != null)
                                present++;

                            text.append(s.roll).append(" - ")
                                    .append(s.name).append("\n")
                                    .append(s.group()).append("\n")
                                    .append(time == null
                                            ? "Not marked"
                                            : "Present at " + time)
                                    .append("\n\n");
                        }

                        text.append("Total: ").append(total)
                                .append("\nPresent: ").append(present)
                                .append("\nNot marked: ")
                                .append(total - present);

                        records.setText(text.toString());
                    };

                    group.setOnItemSelectedListener(
                            new AdapterView.OnItemSelectedListener() {

                                @Override
                                public void onItemSelected(
                                        AdapterView<?> parent,
                                        View view, int position, long id) {

                                    render.run();
                                }

                                @Override
                                public void onNothingSelected(
                                        AdapterView<?> parent) {
                                }
                            });

                    render.run();

                    button("Choose Date", () ->
                            chooseDate(day, this::teacherReport));

                    button("Export CSV", () -> {

                        String selected =
                                group.getSelectedItem().toString();

                        StringBuilder csv = new StringBuilder(
                                "Roll,Name,Department,Class,Section,Date,Status,Time\n");

                        for (CloudStore.Student s : report.students) {

                            if (!inGroup(s, selected))
                                continue;

                            String time =
                                    report.attendance.get(s.uid);

                            csv.append(escapeCsv(s.roll)).append(",")
                                    .append(escapeCsv(s.name)).append(",")
                                    .append(escapeCsv(s.department)).append(",")
                                    .append(escapeCsv(s.className)).append(",")
                                    .append(escapeCsv(s.section)).append(",")
                                    .append(escapeCsv(day)).append(",")
                                    .append(time == null
                                            ? "Not marked" : "Present")
                                    .append(",")
                                    .append(escapeCsv(time))
                                    .append("\n");
                        }

                        pendingCsv = csv.toString();

                        exportLauncher.launch(
                                "Attendance_" + day + ".csv");
                    });

                    button("Back", this::teacherHome);
                });
    }

    // STUDENT DASHBOARD — READ ONLY

    private static class StudentView {

        CloudStore.Student student;

        Map<String, String> attendance;

        StudentView(CloudStore.Student student,
                    Map<String, String> attendance) {

            this.student = student;
            this.attendance = attendance;
        }
    }

    private void studentScreen(StudentView data, String day) {

        teacher = false;

        page("Student Dashboard");

        CloudStore.Student s = data.student;

        label("Welcome, " + s.name, 22);

        label("Roll: " + s.roll, 16);

        label("Department: " + s.department, 16);

        label("Class: " + s.className, 16);

        label("Section: " + s.section, 16);

        label("Attendance Date: " + day, 18);

        String time = data.attendance.get(day);

        TextView attendance = label(
                time == null ? "NOT MARKED" : "PRESENT - " + time, 22);

        attendance.setTextColor(
                time == null ? Color.RED : GREEN);

        button("Choose Date", () ->
                chooseDate(day,
                        selected -> studentScreen(data, selected)));

        button("Refresh My Attendance", () ->

                runJob(() -> new StudentView(
                                store.myProfile(),
                                store.myAttendance()),

                        result -> studentScreen(result, day)));

        label("My Present Days", 19);

        if (data.attendance.isEmpty())
            label("No attendance recorded yet.", 15);

        for (Map.Entry<String, String> entry :
                data.attendance.entrySet()) {

            label(entry.getKey() +
                    " — Present at " + entry.getValue(), 16);
        }

        button("Logout", this::showLogin);
    }

    private void chooseDate(
            String day, Consumer<String> result) {

        String[] parts = day.split("-");

        DatePickerDialog picker = new DatePickerDialog(
                this,

                (view, year, month, date) -> {

                    result.accept(String.format(
                            Locale.US, "%04d-%02d-%02d",
                            year, month + 1, date));
                },

                Integer.parseInt(parts[0]),
                Integer.parseInt(parts[1]) - 1,
                Integer.parseInt(parts[2]));

        picker.getDatePicker()
                .setMaxDate(System.currentTimeMillis());

        picker.show();
    }

    private String escapeCsv(String value) {

        if (value == null)
            value = "";

        String trimmed = value.trim();

        if (!trimmed.isEmpty()
                && "=+-@".indexOf(trimmed.charAt(0)) >= 0)

            value = "'" + value;

        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    // CAMERA FUNCTIONS

    private void cameraView() {

        preview = new PreviewView(this);

        preview.setImplementationMode(
                PreviewView.ImplementationMode.COMPATIBLE);

        preview.setScaleType(
                PreviewView.ScaleType.FIT_CENTER);

        preview.setBackgroundColor(Color.DKGRAY);

        content.addView(preview,
                new LinearLayout.LayoutParams(-1, dp(280)));

        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {

            startCamera();

        } else {

            permissionLauncher.launch(
                    Manifest.permission.CAMERA);
        }
    }

    private void startCamera() {

        if (!teacher || preview == null || destroyed)
            return;

        int token = ++cameraToken;

        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(this);

        future.addListener(() -> {

            if (destroyed || token != cameraToken || preview == null)
                return;

            try {

                cameraProvider = future.get();

                Preview cameraPreview =
                        new Preview.Builder().build();

                cameraPreview.setSurfaceProvider(
                        preview.getSurfaceProvider());

                imageCapture = new ImageCapture.Builder()

                        .setCaptureMode(
                                ImageCapture
                                        .CAPTURE_MODE_MAXIMIZE_QUALITY)

                        .build();

                CameraSelector selector =
                        cameraProvider.hasCamera(
                                CameraSelector.DEFAULT_BACK_CAMERA)

                                ? CameraSelector.DEFAULT_BACK_CAMERA

                                : CameraSelector.DEFAULT_FRONT_CAMERA;

                cameraProvider.unbindAll();

                cameraProvider.bindToLifecycle(
                        this, selector,
                        cameraPreview, imageCapture);

                status.setText("Camera ready");

            } catch (Exception e) {

                imageCapture = null;

                status.setText(
                        "Camera error: " + e.getMessage());
            }

        }, ContextCompat.getMainExecutor(this));
    }

    private void stopCamera() {

        cameraToken++;

        imageCapture = null;

        preview = null;

        if (cameraProvider != null)
            cameraProvider.unbindAll();
    }

    private <T> void takePhoto(
            PhotoJob<T> job, Consumer<T> success) {

        if (busy || !teacher)
            return;

        if (imageCapture == null) {

            message("Camera is not ready");

            return;
        }

        File file;

        try {

            file = File.createTempFile(
                    "classframe_", ".jpg", getCacheDir());

        } catch (IOException e) {

            message("Cannot create camera photo");

            return;
        }

        if (preview.getDisplay() != null) {

            imageCapture.setTargetRotation(
                    preview.getDisplay().getRotation());
        }

        setBusy(true);

        ImageCapture.OutputFileOptions options =
                new ImageCapture.OutputFileOptions.Builder(file)
                        .build();

        imageCapture.takePicture(

                options,

                ContextCompat.getMainExecutor(this),

                new ImageCapture.OnImageSavedCallback() {

                    @Override
                    public void onImageSaved(
                            ImageCapture.OutputFileResults result) {

                        if (destroyed) {

                            file.delete();

                            return;
                        }

                        worker.execute(() -> {

                            Bitmap photo = null;

                            try {

                                photo = decodePhoto(file);

                                if (engine == null)
                                    engine = new FaceEngine(MainActivity.this);

                                T output = job.execute(
                                        photo, engine.detect(photo));

                                runOnUiThread(() -> {

                                    if (destroyed) {

                                        if (output instanceof ScanResult)

                                            ((ScanResult) output).photo.recycle();

                                        return;
                                    }

                                    setBusy(false);

                                    success.accept(output);
                                });

                            } catch (Exception e) {

                                runOnUiThread(() -> {

                                    if (destroyed)
                                        return;

                                    setBusy(false);

                                    status.setText(
                                            "Error: " + e.getMessage());
                                });

                            } finally {

                                if (photo != null)
                                    photo.recycle();

                                file.delete();
                            }
                        });
                    }

                    @Override
                    public void onError(ImageCaptureException e) {

                        file.delete();

                        if (!destroyed) {

                            setBusy(false);

                            status.setText(
                                    "Capture failed: " + e.getMessage());
                        }
                    }
                });
    }

    private Bitmap decodePhoto(File file) throws IOException {

        BitmapFactory.Options options =
                new BitmapFactory.Options();

        options.inJustDecodeBounds = true;

        BitmapFactory.decodeFile(
                file.getAbsolutePath(), options);

        options.inJustDecodeBounds = false;

        options.inSampleSize = 1;

        while (Math.max(options.outWidth, options.outHeight)
                / options.inSampleSize > 3200) {

            options.inSampleSize *= 2;
        }

        Bitmap image = BitmapFactory.decodeFile(
                file.getAbsolutePath(), options);

        if (image == null)
            throw new IOException("Invalid image");

        ExifInterface exif =
                new ExifInterface(file.getAbsolutePath());

        if (exif.isFlipped() || exif.getRotationDegrees() != 0) {

            Matrix matrix = new Matrix();

            if (exif.isFlipped())
                matrix.postScale(-1, 1);

            matrix.postRotate(exif.getRotationDegrees());

            Bitmap rotated = Bitmap.createBitmap(
                    image, 0, 0,
                    image.getWidth(), image.getHeight(),
                    matrix, true);

            if (rotated != image)
                image.recycle();

            image = rotated;
        }

        return image;
    }

    @Override
    protected void onDestroy() {

        destroyed = true;

        stopCamera();

        if (displayedView != null)
            displayedView.setImageDrawable(null);

        if (displayedPhoto != null)
            displayedPhoto.recycle();

        worker.execute(() -> {

            if (engine != null)
                engine.close();
        });

        worker.shutdown();

        super.onDestroy();
    }
}