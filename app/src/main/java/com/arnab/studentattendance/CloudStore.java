package com.arnab.studentattendance;

import android.content.Context;
import android.util.Base64;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.*;
import com.google.firebase.firestore.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

public class CloudStore {

    private final Context context;

    private final FirebaseAuth auth =
            FirebaseAuth.getInstance();

    private final FirebaseFirestore db =
            FirebaseFirestore.getInstance();

    private static boolean configured = false;

    public CloudStore(Context context) {

        this.context = context.getApplicationContext();

        synchronized (CloudStore.class) {

            if (!configured) {

                db.setFirestoreSettings(
                        new FirebaseFirestoreSettings.Builder()
                                .setLocalCacheSettings(
                                        MemoryCacheSettings.newBuilder()
                                                .build())
                                .build());

                configured = true;
            }
        }
    }

    public static class Student {

        public String uid, roll, name;
        public String department, className, section;

        Student(DocumentSnapshot doc) {

            uid = doc.getId();
            roll = doc.getString("roll");
            name = doc.getString("name");
            department = doc.getString("department");
            className = doc.getString("className");
            section = doc.getString("section");
        }

        public String group() {

            return department + " / " + className + " / " + section;
        }

        @Override
        public String toString() {

            return roll + " - " + name;
        }
    }

    private String uid() {

        FirebaseUser user = auth.getCurrentUser();

        if (user == null)
            throw new SecurityException("Please log in first");

        return user.getUid();
    }

    private void requireTeacher() throws Exception {

        DocumentSnapshot doc = Tasks.await(
                db.collection("teachers")
                        .document(uid())
                        .get(Source.SERVER));

        if (!doc.exists())
            throw new SecurityException("Teacher access required");
    }

    public void loginTeacher(String email, String password)
            throws Exception {

        try {

            Tasks.await(
                    auth.signInWithEmailAndPassword(email, password));

            requireTeacher();

        } catch (Exception e) {

            auth.signOut();

            throw e;
        }
    }

    private String studentEmail(String roll) throws Exception {

        String normalized = roll.trim().toUpperCase(Locale.ROOT);

        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(normalized.getBytes(StandardCharsets.UTF_8));

        StringBuilder result = new StringBuilder("s");

        for (int i = 0; i < 24; i++) {

            result.append(String.format(
                    Locale.US, "%02x", hash[i] & 255));
        }

        return result + "@classframe.example";
    }

    private String generateCode() {

        byte[] random = new byte[16];

        new SecureRandom().nextBytes(random);

        return Base64.encodeToString(
                random,
                Base64.URL_SAFE |
                        Base64.NO_WRAP |
                        Base64.NO_PADDING);
    }

    public Student loginStudent(String roll, String code)
            throws Exception {

        try {

            Tasks.await(auth.signInWithEmailAndPassword(
                    studentEmail(roll), code));

            return myProfile();

        } catch (Exception e) {

            auth.signOut();

            throw e;
        }
    }

    public Student myProfile() throws Exception {

        DocumentSnapshot doc = Tasks.await(
                db.collection("students")
                        .document(uid())
                        .get(Source.SERVER));

        if (!doc.exists())
            throw new SecurityException("Student not registered");

        return new Student(doc);
    }

    public String registerStudent(
            String roll,
            String name,
            String department,
            String className,
            String section,
            List<float[]> samples) throws Exception {

        requireTeacher();

        if (samples.size() != 3)
            throw new IllegalArgumentException("Capture 3 samples");

        String code = generateCode();

        // Separate Firebase Auth instance keeps teacher logged in.

        FirebaseApp secondary = FirebaseApp.initializeApp(
                context,
                FirebaseApp.getInstance().getOptions(),
                "enroll-" + UUID.randomUUID());

        FirebaseAuth studentAuth = FirebaseAuth.getInstance(secondary);

        FirebaseUser created = null;

        try {

            AuthResult result = Tasks.await(
                    studentAuth.createUserWithEmailAndPassword(
                            studentEmail(roll), code));

            created = result.getUser();

            if (created == null)
                throw new IllegalStateException("Account creation failed");

            String studentUid = created.getUid();

            Map<String, Object> student = new HashMap<>();

            student.put("roll", roll);
            student.put("name", name);
            student.put("department", department);
            student.put("className", className);
            student.put("section", section);

            ByteBuffer buffer =
                    ByteBuffer.allocate(3 * 256 * 4);

            for (float[] sample : samples) {

                if (sample.length != 256)
                    throw new IllegalArgumentException("Wrong model");

                for (float value : sample)
                    buffer.putFloat(value);
            }

            Map<String, Object> template = new HashMap<>();

            template.put("features", Blob.fromBytes(buffer.array()));

            template.put("model", "intel0095-v1");

            WriteBatch batch = db.batch();

            batch.set(db.collection("students")
                    .document(studentUid), student);

            batch.set(db.collection("templates")
                    .document(studentUid), template);

            Tasks.await(batch.commit());

            return code;

        } catch (Exception e) {

            // Best-effort cleanup of a newly created account.

            if (created != null) {

                try {
                    Tasks.await(created.delete());
                } catch (Exception ignored) {
                }
            }

            throw e;

        } finally {

            studentAuth.signOut();

            secondary.delete();
        }
    }

    public List<Student> students() throws Exception {

        requireTeacher();

        QuerySnapshot result = Tasks.await(
                db.collection("students").get(Source.SERVER));

        List<Student> list = new ArrayList<>();

        for (DocumentSnapshot doc : result.getDocuments())
            list.add(new Student(doc));

        list.sort(Comparator.comparing(
                s -> s.group() + "/" + s.roll));

        return list;
    }

    public Map<String, List<float[]>> templates(
            Set<String> allowedIds) throws Exception {

        requireTeacher();

        Map<String, List<float[]>> map = new HashMap<>();

        QuerySnapshot result = Tasks.await(
                db.collection("templates").get(Source.SERVER));

        for (DocumentSnapshot doc : result.getDocuments()) {

            if (!allowedIds.contains(doc.getId()))
                continue;

            if (!"intel0095-v1".equals(doc.getString("model")))
                continue;

            Blob blob = doc.getBlob("features");

            if (blob == null)
                continue;

            byte[] bytes = blob.toBytes();

            if (bytes.length != 3 * 256 * 4)
                continue;

            ByteBuffer buffer = ByteBuffer.wrap(bytes);

            List<float[]> samples = new ArrayList<>();

            for (int j = 0; j < 3; j++) {

                float[] vector = new float[256];

                for (int i = 0; i < vector.length; i++)
                    vector[i] = buffer.getFloat();

                samples.add(vector);
            }

            map.put(doc.getId(), samples);
        }

        return map;
    }

    public int markAttendance(
            Set<String> ids, String day, String time)
            throws Exception {

        requireTeacher();

        return Tasks.await(db.runTransaction(transaction -> {

            List<DocumentReference> missing = new ArrayList<>();

            // Read all records before writing.

            for (String id : ids) {

                DocumentReference ref = db.collection("attendance")
                        .document(id + "_" + day);

                if (!transaction.get(ref).exists())
                    missing.add(ref);
            }

            for (DocumentReference ref : missing) {

                String id = ref.getId().substring(
                        0, ref.getId().length() - day.length() - 1);

                Map<String, Object> data = new HashMap<>();

                data.put("uid", id);
                data.put("day", day);
                data.put("time", time);

                transaction.set(ref, data);
            }

            return missing.size();
        }));
    }

    public Map<String, String> teacherAttendance(String day)
            throws Exception {

        requireTeacher();

        QuerySnapshot result = Tasks.await(
                db.collection("attendance")
                        .whereEqualTo("day", day)
                        .get(Source.SERVER));

        Map<String, String> map = new HashMap<>();

        for (DocumentSnapshot doc : result.getDocuments())
            map.put(doc.getString("uid"), doc.getString("time"));

        return map;
    }

    public Map<String, String> myAttendance() throws Exception {

        String currentUid = uid();

        QuerySnapshot result = Tasks.await(
                db.collection("attendance")
                        .whereEqualTo("uid", currentUid)
                        .get(Source.SERVER));

        Map<String, String> map =
                new TreeMap<>(Collections.reverseOrder());

        for (DocumentSnapshot doc : result.getDocuments())
            map.put(doc.getString("day"), doc.getString("time"));

        return map;
    }

    public void logout() {

        auth.signOut();
    }
}