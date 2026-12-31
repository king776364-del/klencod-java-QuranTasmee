package com.quran.tasmee;

import android.app.*;
import android.graphics.*;
import android.os.*;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.*;
import org.vosk.*;
import org.vosk.android.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.zip.*;

public class MainActivity extends Activity implements RecognitionListener {
    static final String PAGES = "https://android.quran.com/data/width_1024/page%03d.png";
    static final String TEXT = "https://api.alquran.cloud/v1/quran/quran-simple-clean";
    static final String MODEL = "https://alphacephei.com/vosk/models/vosk-model-ar-mgb2-0.4.zip";

    static final int OFFSET = 0; // عدد صفحات الغلاف قبل الفاتحة في ملف PDF
    static final int[] STARTS = {1,2,45,69,95,115,136,160,169,187,199,212,225,231,237,242,255,266,277,284,294,302,311,319,329,335,345,354,364,371,377,381,383,393,399,404,410,417,422,431,439,445,451,457,460,464,468,472,477,479,482,485,487,490,493,496,499,504,507,510,513,515,516,518,520,522,524,526,529,531,533,534,537,538,540,542,544,545,547,548,550,551,552,553,554,555,556,556,557,559,559,560,561,561,562,562,563,563,564,564,565,565,566,566,566,567,567,567,568,568,568,569,569,569}; // صفحة بداية كل سورة في quran.pdf
    JSONArray surahs;
    Model model;
    SpeechService mic;
    TextToSpeech tts;
    TextView shown;
    List<String> words = new ArrayList<>();
    int pos, used, errors, page = 1;
    long muteUntil;
    boolean inSub;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        tts = new TextToSpeech(this, s -> { if (s == TextToSpeech.SUCCESS) tts.setLanguage(new Locale("ar")); });
        home();
    }

    File file(String n) { return new File(getFilesDir(), n); }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(32, 64, 32, 32);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return l;
    }

    void button(LinearLayout l, String t, Runnable r) {
        Button x = new Button(this);
        x.setText(t);
        x.setTextSize(20);
        x.setOnClickListener(v -> r.run());
        l.addView(x);
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    void home() {
        stopMic();
        inSub = false;
        LinearLayout l = column();
        if (file("ready").exists()) {
            button(l, "المصحف", () -> { if (load()) reader(getPreferences(0).getInt("last", 1)); });
            button(l, "فهرس السور", () -> pickSurah(false));
            button(l, "التسميع", () -> pickSurah(true));
        } else {
            TextView t = new TextView(this);
            t.setTextSize(18);
            t.setText("أول تشغيل: يحتاج إنترنت مرة واحدة (استخدم واي فاي، الحجم كبير)");
            l.addView(t);
            button(l, "تنزيل البيانات", () -> download(t));
        }
        setContentView(l);
    }

    void fetch(String url, File out) throws IOException {
        if (out.exists()) return;
        File part = new File(out.getPath() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode() + " " + url);
        try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(part)) { copy(in, o); }
        if (!part.renameTo(out)) throw new IOException("rename");
    }

    void copy(InputStream in, OutputStream o) throws IOException {
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
    }

    void download(TextView t) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        t.setText("جارٍ التنزيل...");
        new Thread(() -> {
            try {
                fetch(TEXT, file("quran.json"));
                for (int i = 1; !hasPdf() && i <= 604; i++) {
                    int n = i;
                    runOnUiThread(() -> t.setText("الصفحات " + n + " / 604"));
                    fetch(String.format(Locale.US, PAGES, i), file("p" + i + ".png"));
                }
                runOnUiThread(() -> t.setText("تنزيل نموذج الصوت وفكه..."));
                File zip = file("model.zip");
                fetch(MODEL, zip);
                String root = getFilesDir().getCanonicalPath() + File.separator;
                try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
                    for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                        File f = file(e.getName());
                        if (!f.getCanonicalPath().startsWith(root)) throw new IOException("zip");
                        if (e.isDirectory()) { f.mkdirs(); continue; }
                        f.getParentFile().mkdirs();
                        try (OutputStream o = new FileOutputStream(f)) { copy(z, o); }
                    }
                }
                zip.delete();
                file("ready").createNewFile();
                runOnUiThread(this::home);
            } catch (Exception e) {
                runOnUiThread(() -> t.setText("تعذر التنزيل، اضغط مرة أخرى للمتابعة\n" + e.getMessage()));
            }
        }).start();
    }

    boolean load() {
        if (surahs != null) return true;
        try (InputStream in = new FileInputStream(file("quran.json"))) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            copy(in, o);
            surahs = new JSONObject(o.toString("UTF-8")).getJSONObject("data").getJSONArray("surahs");
            return true;
        } catch (Exception e) { toast("ملف القرآن تالف"); return false; }
    }

    void pickSurah(boolean tasmee) {
        if (!load()) return;
        String[] names = new String[surahs.length()];
        for (int i = 0; i < names.length; i++) names[i] = (i + 1) + ". " + surahs.optJSONObject(i).optString("name");
        new AlertDialog.Builder(this).setTitle("اختر السورة").setItems(names, (d, i) -> {
            if (tasmee) tasmee(i);
            else reader(STARTS[i]);
        }).show();
    }

    boolean hasPdf() {
        try { return Arrays.asList(getAssets().list("")).contains("quran.pdf"); }
        catch (IOException e) { return false; }
    }

    Bitmap pageImage() {
        if (!hasPdf()) return BitmapFactory.decodeFile(file("p" + page + ".png").getPath());
        try {
            File f = file("quran.pdf");
            if (!f.exists()) {
                File part = file("quran.pdf.part");
                try (InputStream in = getAssets().open("quran.pdf"); OutputStream o = new FileOutputStream(part)) { copy(in, o); }
                part.renameTo(f);
            }
            try (ParcelFileDescriptor d = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                 android.graphics.pdf.PdfRenderer r = new android.graphics.pdf.PdfRenderer(d);
                 android.graphics.pdf.PdfRenderer.Page pg = r.openPage(Math.min(r.getPageCount(), page + OFFSET) - 1)) {
                int w = getResources().getDisplayMetrics().widthPixels;
                Bitmap b = Bitmap.createBitmap(w, w * pg.getHeight() / pg.getWidth(), Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                pg.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            }
        } catch (Exception e) { toast("تعذر فتح ملف PDF"); return null; }
    }

    void reader(int p) {
        inSub = true;
        page = Math.max(1, Math.min(569, p));
        getPreferences(0).edit().putInt("last", page).apply();
        boolean night = getPreferences(0).getBoolean("night", false);
        LinearLayout l = column();
        l.setPadding(0, 48, 0, 0);
        l.setBackgroundColor(night ? Color.BLACK : Color.WHITE);
        ImageView img = new ImageView(this);
        img.setImageBitmap(pageImage());
        if (night) img.setColorFilter(new ColorMatrixColorFilter(new float[]{
                -1,0,0,0,255, 0,-1,0,0,255, 0,0,-1,0,255, 0,0,0,1,0}));
        GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float x, float y) {
                reader(page + (x > 0 ? 1 : -1));
                return true;
            }
        });
        img.setOnTouchListener((v, e) -> g.onTouchEvent(e));
        l.addView(img, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = new LinearLayout(this);
        button(bar, "صفحة " + page, () -> {
            EditText in = new EditText(this);
            in.setInputType(InputType.TYPE_CLASS_NUMBER);
            new AlertDialog.Builder(this).setTitle("رقم الصفحة").setView(in).setPositiveButton("اذهب", (d, w) -> {
                try { reader(Integer.parseInt(in.getText().toString())); } catch (NumberFormatException e) { toast("رقم غير صحيح"); }
            }).show();
        });
        button(bar, "علامة", () -> { getPreferences(0).edit().putInt("mark", page).apply(); toast("حُفظت"); });
        button(bar, "للعلامة", () -> reader(getPreferences(0).getInt("mark", 1)));
        button(bar, "ليلي", () -> { getPreferences(0).edit().putBoolean("night", !night).apply(); reader(page); });
        l.addView(bar);
        setContentView(l);
    }

    static String norm(String s) {
        return s.replaceAll("[\\u064B-\\u065F\\u0670\\u0640]", "")
                .replaceAll("[أإآٱ]", "ا").replace('ى', 'ي').replace('ة', 'ه')
                .replace('ؤ', 'و').replace('ئ', 'ي').replace("\uFEFF", "").trim();
    }

    void tasmee(int i) {
        if (checkSelfPermission("android.permission.RECORD_AUDIO") != 0) {
            requestPermissions(new String[]{"android.permission.RECORD_AUDIO"}, 1);
            toast("اسمح بالميكروفون ثم اختر السورة مرة أخرى");
            return;
        }
        stopMic();
        inSub = true;
        words.clear();
        JSONArray a = surahs.optJSONObject(i).optJSONArray("ayahs");
        for (int j = 0; j < a.length(); j++) {
            String[] w = a.optJSONObject(j).optString("text").trim().split("\\s+");
            // البسملة في أول السورة لا تُحتسب (عدا الفاتحة والتوبة)
            for (int k = (j == 0 && i != 0 && i != 8 ? 4 : 0); k < w.length; k++) words.add(w[k]);
        }
        pos = used = errors = 0;
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(Color.BLACK);
        shown = new TextView(this);
        shown.setTextColor(Color.WHITE);
        shown.setTextSize(28);
        shown.setTextDirection(View.TEXT_DIRECTION_RTL);
        shown.setPadding(32, 64, 32, 64);
        s.addView(shown);
        setContentView(s);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        toast("جارٍ تجهيز الميكروفون...");
        new Thread(() -> {
            try {
                if (model == null) model = new Model(file("vosk-model-ar-mgb2-0.4").getPath());
                runOnUiThread(() -> {
                    if (!inSub || mic != null) return;
                    try {
                        mic = new SpeechService(new Recognizer(model, 16000f), 16000f);
                        mic.startListening(this);
                        toast("ابدأ القراءة");
                    } catch (IOException e) { toast("تعذر فتح الميكروفون"); }
                });
            } catch (Exception e) { runOnUiThread(() -> toast("تعذر تحميل النموذج")); }
        }).start();
    }

    void check(String json, String key, boolean done) {
        String[] h = new String[0];
        try { h = new JSONObject(json).optString(key).trim().split("\\s+"); } catch (JSONException ignored) {}
        int end = done ? h.length : h.length - 1; // آخر كلمة في النتيجة الجزئية قد تتغير
        while (used < end && pos < words.size() && System.currentTimeMillis() > muteUntil) {
            String said = norm(h[used++]);
            if (said.isEmpty()) continue;
            if (said.equals(norm(words.get(pos)))) {
                shown.append(words.get(pos++) + " ");
                errors = 0;
                if (pos == words.size()) { shown.append("\n\nأتممت السورة، بارك الله فيك"); stopMic(); }
            } else if (pos > 0 && said.equals(norm(words.get(pos - 1)))) {
                continue; // إعادة الكلمة السابقة ليست خطأ
            } else {
                errors++;
                ((Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(300);
                tts.speak(errors > 1 ? words.get(pos) : "أعد", TextToSpeech.QUEUE_FLUSH, null, "e");
                muteUntil = System.currentTimeMillis() + 1500;
                used = h.length;
            }
        }
        if (done) used = 0;
    }

    @Override public void onPartialResult(String s) { check(s, "partial", false); }
    @Override public void onResult(String s) { check(s, "text", true); }
    @Override public void onFinalResult(String s) {}
    @Override public void onError(Exception e) { toast("خطأ في الميكروفون"); }
    @Override public void onTimeout() {}

    void stopMic() { if (mic != null) { mic.stop(); mic.shutdown(); mic = null; } }

    @Override public void onBackPressed() { if (inSub) home(); else super.onBackPressed(); }
    @Override protected void onStop() { super.onStop(); if (mic != null) home(); }
    @Override protected void onDestroy() { stopMic(); tts.shutdown(); super.onDestroy(); }
}