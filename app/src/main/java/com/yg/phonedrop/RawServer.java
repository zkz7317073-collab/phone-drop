package com.yg.phonedrop;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** 手写 HTTP 服务：不依赖第三方库，行为可控 */
public class RawServer {

    public interface Log { void on(String s); }

    private final int port;
    private final File dir;
    private final Log log;
    private ServerSocket ss;
    private volatile boolean running;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final java.util.concurrent.atomic.AtomicInteger active =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private int actualPort;

    public RawServer(int startPort, File dir, Log log) {
        this.port = startPort;
        this.dir = dir;
        this.log = log;
        this.actualPort = startPort;
    }

    public int getPort() { return actualPort; }

    public void start() throws Exception {
        // 依次尝试端口，避开被旧进程占住/僵尸监听的端口
        Exception last = null;
        for (int p = port; p < port + 12; p++) {
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(false);       // 关键：不复用，避免连到旧 socket
                ss.bind(new java.net.InetSocketAddress("0.0.0.0", p));
                actualPort = p;
                if (p != port) log.on("端口 " + port + " 被占用，改用 " + p);
                break;
            } catch (Exception e) {
                last = e;
                try { if (ss != null) ss.close(); } catch (Exception ignored) {}
                ss = null;
            }
        }
        if (ss == null) throw new Exception("8080-8091 全部被占用", last);
        running = true;
        Thread t = new Thread(() -> {
            log.on("服务已监听 " + actualPort);
            while (running) {
                try {
                    Socket c = ss.accept();
                    if (active.get() >= 8) {
                        log.on("连接过多，拒绝一个");
                        try { c.close(); } catch (Exception ignored) {}
                        continue;
                    }
                    active.incrementAndGet();
                    pool.execute(() -> {
                        try { handle(c); }
                        finally { active.decrementAndGet(); }
                    });
                } catch (Exception e) {
                    if (running) log.on("accept 出错: " + e.getMessage());
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        running = false;
        try { if (ss != null) ss.close(); } catch (Exception ignored) {}
        log.on("服务已停止");
    }

    public boolean isRunning() { return running; }

    /** 离线自检：不经过网络，直接生成页面，验证页面构建是否正常 */
    public String offlineCheck() {
        long t0 = System.currentTimeMillis();
        String html = page();
        long dt = System.currentTimeMillis() - t0;
        return "离线生成成功 " + html.length() + " 字节，耗时 " + dt + "ms";
    }

    private void handle(Socket c) {
        try (Socket s = c) {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            // 决定性实验：连上就先发一行，验证写通道是否可用
            try {
                out.write("HELLO\n".getBytes("UTF-8"));
                out.flush();
                log.on("已发送握手 HELLO");
            } catch (Exception e) {
                log.on("握手失败: " + e.getClass().getSimpleName() + " " + e.getMessage());
            }

            String head = readHead(in);
            if (head == null) return;
            String[] lines = head.split("\r\n");
            String[] first = lines[0].split(" ");
            String method = first[0], path = first.length > 1 ? first[1] : "/";

            int clen = 0;
            for (String l : lines) {
                if (l.toLowerCase().startsWith("content-length:")) {
                    clen = Integer.parseInt(l.substring(15).trim());
                }
            }
            log.on(method + " " + path + (clen > 0 ? " (" + clen + "B)" : ""));

            if ("POST".equals(method)) {
                byte[] body = readN(in, clen);
                int n = saveMultipart(body, lines);
                respond(out, 302, "text/plain", new byte[0], "Location: /?ok=" + n + "\r\n");
                return;
            }

            if (path.startsWith("/ping")) {
                respond(out, 200, "text/plain", "pong".getBytes(), "");
                log.on("ping 已响应");
                return;
            }

            if (path.startsWith("/f/")) {
                String name = URLDecoder.decode(path.substring(3), "UTF-8");
                File f = new File(dir, name);
                if (!f.exists()) { respond(out, 404, "text/plain", "not found".getBytes(), ""); return; }
                byte[] data = readAll(f);
                respond(out, 200, "application/octet-stream", data,
                        "Content-Disposition: attachment; filename*=UTF-8''" + enc(name) + "\r\n");
                return;
            }

            long t0 = System.currentTimeMillis();
            log.on("开始生成页面…");
            String html = page();
            long t1 = System.currentTimeMillis();
            log.on("页面生成耗时 " + (t1 - t0) + "ms，长度 " + html.length());
            byte[] b2 = html.getBytes("UTF-8");
            respond(out, 200, "text/html; charset=utf-8", b2, "");
            log.on("响应已发出 " + (System.currentTimeMillis() - t1) + "ms");
        } catch (Exception e) {
            log.on("处理出错: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    /** 读 HTTP 头：正确识别 \r\n\r\n 结束符 */
    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            bos.write(b);
            byte[] a = bos.toByteArray();
            int n = a.length;
            if (n >= 4 && a[n - 4] == '\r' && a[n - 3] == '\n'
                    && a[n - 2] == '\r' && a[n - 1] == '\n') {
                break;
            }
            if (n > 65536) break;
        }
        if (bos.size() == 0) return null;
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static byte[] readN(InputStream in, int n) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(n, 1024));
        byte[] buf = new byte[8192];
        int left = n;
        while (left > 0) {
            int r = in.read(buf, 0, Math.min(buf.length, left));
            if (r < 0) break;
            bos.write(buf, 0, r);
            left -= r;
        }
        return bos.toByteArray();
    }

    private static byte[] readAll(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            return readN(in, (int) Math.min(f.length(), Integer.MAX_VALUE));
        }
    }

    private static void respond(OutputStream out, int code, String mime,
                                byte[] body, String extra) throws Exception {
        String reason = code == 200 ? "OK" : code == 302 ? "Found" : code == 404 ? "Not Found" : "OK";
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(" ").append(reason).append("\r\n");
        h.append("Content-Type: ").append(mime).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        h.append("Cache-Control: no-cache\r\n");
        h.append(extra);
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    /** 从 multipart 里提取文件并落盘 */
    private int saveMultipart(byte[] body, String[] headLines) {
        String boundary = null;
        for (String l : headLines) {
            if (l.toLowerCase().startsWith("content-type:") && l.contains("boundary=")) {
                boundary = l.substring(l.indexOf("boundary=") + 9).trim();
            }
        }
        if (boundary == null) return 0;
        String delim = "--" + boundary;
        byte[] db = delim.getBytes();
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i + db.length <= body.length; i++) {
            boolean ok = true;
            for (int j = 0; j < db.length; j++) {
                if (body[i + j] != db[j]) { ok = false; break; }
            }
            if (ok) { idx.add(i); i += db.length - 1; }
        }
        int saved = 0;
        for (int k = 0; k + 1 < idx.size(); k++) {
            int start = idx.get(k) + db.length;
            int end = idx.get(k + 1);
            // 跳过 \r\n
            while (start < end && (body[start] == '\r' || body[start] == '\n')) start++;
            while (end > start && (body[end - 1] == '\r' || body[end - 1] == '\n')) end--;
            if (end <= start) continue;
            String part = new String(body, start, Math.min(end - start, 2048), java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!part.contains("filename=")) continue;
            int hp = part.indexOf("\r\n\r\n");
            if (hp < 0) continue;
            int dataStart = start + hp + 4;
            String fn = "file_" + System.currentTimeMillis();
            int fpos = part.indexOf("filename=\"");
            if (fpos >= 0) {
                int e2 = part.indexOf('"', fpos + 10);
                if (e2 > fpos) {
                    String raw = part.substring(fpos + 10, e2);
                    if (!raw.isEmpty()) fn = decodeName(raw);
                }
            }
            File dst = unique(dir, fn);
            try (OutputStream os = new FileOutputStream(dst)) {
                os.write(body, dataStart, Math.max(0, end - dataStart));
            } catch (Exception e) {
                log.on("写文件失败: " + e.getMessage());
                continue;
            }
            saved++;
            log.on("已保存: " + dst.getName());
        }
        return saved;
    }

    private static String decodeName(String raw) {
        try {
            // 浏览器一般直接发 UTF-8 字节
            byte[] b = raw.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            String s = new String(b, java.nio.charset.StandardCharsets.UTF_8);
            return s.replace("\\", "_").replace("/", "_");
        } catch (Exception e) {
            return raw;
        }
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int i = name.lastIndexOf('.');
        if (i > 0) { base = name.substring(0, i); ext = name.substring(i); }
        int k = 1;
        while (f.exists()) { f = new File(dir, base + "_" + k + ext); k++; }
        return f;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); }
        catch (Exception e) { return s; }
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String human(long b) {
        if (b < 1024) return b + " B";
        if (b < 1048576) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1073741824L) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(Locale.US, "%.2f GB", b / 1073741824.0);
    }

    private String page() {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><meta charset='utf-8'>")
          .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
          .append("<title>局域网快传</title><style>")
          .append("body{font-family:-apple-system,system-ui;max-width:760px;margin:0 auto;padding:20px;background:#f6f7f9;color:#222}")
          .append("h2{margin:0 0 4px}.sub{color:#888;font-size:13px;margin-bottom:16px}")
          .append("#drop{border:2px dashed #bbb;border-radius:12px;padding:34px;text-align:center;background:#fff;color:#888;margin-bottom:18px}")
          .append("#drop.on{border-color:#2f81f7;background:#eef5ff;color:#2f81f7}")
          .append("table{width:100%;border-collapse:collapse;background:#fff;border-radius:10px;overflow:hidden}")
          .append("th,td{padding:10px 12px;text-align:left;font-size:14px;border-bottom:1px solid #eee}")
          .append("th{background:#fafbfc;color:#666}tr:last-child td{border-bottom:0}")
          .append("a{color:#2f81f7;text-decoration:none}")
          .append(".bar{height:6px;background:#e5e7eb;border-radius:3px;overflow:hidden;margin-top:10px;display:none}")
          .append(".bar i{display:block;height:100%;width:0;background:#2f81f7;transition:width .15s}")
          .append("</style></head><body><h2>局域网快传</h2>")
          .append("<div class='sub'>手机 ↔ 电脑 · 不走服务器</div>")
          .append("<form id='f' method='post' enctype='multipart/form-data'>")
          .append("<div id='drop'>拖文件到这里，或 <u>点我选择</u>")
          .append("<input id='inp' type='file' name='files' multiple style='display:none'></div>")
          .append("<div class='bar' id='bar'><i></i></div></form>");

        List<File> files = new ArrayList<>();
        File[] arr = dir.listFiles();
        if (arr != null) for (File f : arr) if (f.isFile()) files.add(f);
        files.sort((x, y) -> Long.compare(y.lastModified(), x.lastModified()));

        sb.append("<table><tr><th>文件名</th><th>大小</th><th>时间</th></tr>");
        if (files.isEmpty()) {
            sb.append("<tr><td colspan='3' style='color:#999'>还没有文件</td></tr>");
        } else {
            SimpleDateFormat f2 = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            for (File f : files) {
                sb.append("<tr><td><a href='/f/").append(enc(f.getName())).append("'>")
                  .append(esc(f.getName())).append("</a></td><td>").append(human(f.length()))
                  .append("</td><td>").append(f2.format(new Date(f.lastModified())))
                  .append("</td></tr>");
            }
        }
        sb.append("</table><div class='sub' style='margin-top:14px'>目录：")
          .append(esc(dir.getAbsolutePath())).append("</div>");

        sb.append("<script>")
          .append("var d=document.getElementById('drop'),i=document.getElementById('inp'),")
          .append("b=document.getElementById('bar');")
          .append("d.onclick=function(){i.click()};")
          .append("i.onchange=function(){if(i.files.length)up()};")
          .append("d.ondragover=function(e){e.preventDefault();d.className='on'};")
          .append("d.ondragleave=function(){d.className=''};")
          .append("d.ondrop=function(e){e.preventDefault();d.className='';i.files=e.dataTransfer.files;up()};")
          .append("function up(){var fd=new FormData();")
          .append("for(var k=0;k<i.files.length;k++)fd.append('files',i.files[k]);")
          .append("var x=new XMLHttpRequest();x.open('POST','/');b.style.display='block';")
          .append("x.upload.onprogress=function(e){if(e.lengthComputable)b.firstChild.style.width=(e.loaded/e.total*100)+'%'};")
          .append("x.onload=function(){location.href='/'};")
          .append("x.onerror=function(){alert('上传失败');b.style.display='none'};x.send(fd)}")
          .append("</script></body></html>");
        return sb.toString();
    }
}
