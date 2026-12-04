package com.yg.phonedrop;

import android.os.Bundle;
import android.os.Environment;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;

/**
 * 局域网快传 v0.1
 * 手机开一个 HTTP 服务，电脑浏览器打开同一网址即可互传文件
 */
public class MainActivity extends AppCompatActivity {

    private TextView tvUrl, tvInfo;
    private Button btnToggle;
    private SimpleServer server;
    private File dir;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PhoneDrop");
        if (!dir.exists()) dir.mkdirs();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("局域网快传");
        title.setTextSize(22);
        root.addView(title);

        tvUrl = new TextView(this);
        tvUrl.setTextSize(17);
        tvUrl.setPadding(0, pad, 0, pad);
        tvUrl.setText("服务未启动");
        root.addView(tvUrl);

        btnToggle = new Button(this);
        btnToggle.setText("启动服务");
        btnToggle.setOnClickListener(v -> toggle());
        root.addView(btnToggle);

        tvInfo = new TextView(this);
        tvInfo.setTextSize(13);
        tvInfo.setPadding(0, pad, 0, 0);
        tvInfo.setText("文件保存目录：\n" + dir.getAbsolutePath()
                + "\n\n用法：\n1. 手机和电脑连同一个 WiFi\n2. 点启动服务\n"
                + "3. 电脑浏览器打开上面显示的网址\n4. 拖文件上传 / 点文件名下载");
        root.addView(tvInfo);

        setContentView(root);
    }

    private void toggle() {
        if (server != null && server.isAlive()) {
            server.stop();
            server = null;
            btnToggle.setText("启动服务");
            tvUrl.setText("服务已停止");
            return;
        }
        String ip = NetUtils.wifiIp(this);
        boolean loopbackOnly = (ip == null);
        if (loopbackOnly) ip = "127.0.0.1";
        try {
            server = new SimpleServer(8080, dir, this);
            server.start();
            btnToggle.setText("停止服务");
            if (loopbackOnly) {
                tvUrl.setText("本机测试地址：\nhttp://127.0.0.1:8080\n\n（没连 WiFi，只能用本机浏览器）");
            } else {
                tvUrl.setText("电脑浏览器打开：\nhttp://" + ip + ":8080");
            }
        } catch (Exception e) {
            Toast.makeText(this, "启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        super.onDestroy();
    }
}
