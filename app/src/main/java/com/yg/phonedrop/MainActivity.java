package com.yg.phonedrop;

import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;

public class MainActivity extends AppCompatActivity implements RawServer.Log {

    private TextView tvUrl, tvLog;
    private Button btnToggle, selfTestBtn;
    private boolean testing = false;
    private RawServer server;
    private File dir;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder logs = new StringBuilder();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PhoneDrop");
        if (!dir.exists()) dir.mkdirs();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("局域网快传 v0.7");
        title.setTextSize(20);
        root.addView(title);

        tvUrl = new TextView(this);
        tvUrl.setTextSize(16);
        tvUrl.setPadding(0, pad, 0, pad);
        tvUrl.setText("服务未启动");
        root.addView(tvUrl);

        btnToggle = new Button(this);
        btnToggle.setText("启动服务");
        btnToggle.setOnClickListener(v -> toggle());
        root.addView(btnToggle);

        selfTestBtn = new Button(this);
        selfTestBtn.setText("自检");
        selfTestBtn.setOnClickListener(v -> selfTest());
        root.addView(selfTestBtn);

        tvLog = new TextView(this);
        tvLog.setTextSize(11);
        tvLog.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(tvLog);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        append("目录：" + dir.getAbsolutePath());
    }

    private void toggle() {
        if (server != null && server.isRunning()) {
            server.stop();
            server = null;
            btnToggle.setText("启动服务");
            tvUrl.setText("服务已停止");
            return;
        }
        String ip = NetUtils.wifiIp(this);
        boolean loopOnly = (ip == null);
        if (loopOnly) ip = "127.0.0.1";
        try {
            server = new RawServer(8080, dir, this);
            server.start();
            btnToggle.setText("停止服务");
            int real = server.getPort();
            tvUrl.setText(loopOnly
                ? "本机测试：http://127.0.0.1:" + real + "\n（未连 WiFi，仅本机可访问）"
                : "电脑浏览器打开：\nhttp://" + ip + ":" + real);
        } catch (Exception e) {
            append("启动失败：" + e);
            Toast.makeText(this, "启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 从 App 内部请求一次自己的服务，看通不通 */
    private void selfTest() {
        if (testing) return;                       // 防抖：测试中不响应
        if (server == null || !server.isRunning()) {
            append("先启动服务");
            return;
        }
        testing = true;
        selfTestBtn.setEnabled(false);
        selfTestBtn.setText("测试中…");
        append(server.offlineCheck());
        append("自检中…");
        new Thread(() -> {
            try {
                java.net.Socket s = new java.net.Socket("127.0.0.1", server.getPort());
                s.setSoTimeout(15000);
                java.io.InputStream in = s.getInputStream();
                java.io.OutputStream o = s.getOutputStream();
                byte[] hb = new byte[64];
                int hn = in.read(hb);
                String hello = hn > 0 ? new String(hb, 0, hn, "UTF-8").trim() : "(没收到握手)";
                append("握手: " + hello);
                o.write(("GET /ping HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n").getBytes());
                o.flush();
                byte[] buf = new byte[256];
                int n = in.read(buf);
                String resp = n > 0 ? new String(buf, 0, n, "UTF-8").split("\r\n")[0] : "(响应没回来)";
                append("响应: " + resp);
                s.close();
            } catch (Exception e) {
                append("自检失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
            } finally {
                runOnUiThread(() -> {
                    testing = false;
                    selfTestBtn.setEnabled(true);
                    selfTestBtn.setText("自检");
                });
            }
        }).start();
    }

    @Override
    public void on(String s) {
        append(s);
    }

    private void append(String s) {
        ui.post(() -> {
            logs.insert(0, "▸ " + s + "\n");
            if (logs.length() > 4000) logs.setLength(4000);
            tvLog.setText(logs);
        });
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        super.onDestroy();
    }
}
