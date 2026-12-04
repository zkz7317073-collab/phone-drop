package com.yg.phonedrop;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

/** 极简文件服务器：上传 + 列表 + 下载 */
public class SimpleServer extends NanoHTTPD {

    private final File dir;
    private final Context ctx;

    public SimpleServer(int port, File dir, Context ctx) {
        super(port);
        this.dir = dir;
        this.ctx = ctx;
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = session.getUri();

        try {
            // 下载
            if (uri.startsWith("/f/")) {
                String name = URLDecoder.decode(uri.substring(3), "UTF-8");
                File f = new File(dir, name);
                if (!f.exists() || !f.getCanonicalPath().startsWith(dir.getCanonicalPath())) {
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found");
                }
                FileInputStream in = new FileInputStream(f);
                return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", in, f.length());
            }

            // 上传
            if (Method.POST.equals(session.getMethod())) {
                Map<String, String> files = new java.util.HashMap<>();
                session.parseBody(files);
                int ok = 0;
                for (Map.Entry<String, String> e : files.entrySet()) {
                    File tmp = new File(e.getValue());
                    if (!tmp.exists() || tmp.length() == 0) continue;
                    String name = safeName(e.getKey());
                    File dst = unique(dir, name);
                    copy(tmp, dst);
                    ok++;
                }
                return redirect("/?ok=" + ok);
            }

            // 首页
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page());
        } catch (Exception ex) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain",
                    "err: " + ex.getMessage());
        }
    }

    private Response redirect(String to) {
        Response r = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
        r.addHeader("Location", to);
        return r;
    }

    private static String safeName(String n) {
        if (n == null || n.isEmpty()) return "file_" + System.currentTimeMillis();
        n = n.replace("\\", "_").replace("/", "_").trim();
        return n.isEmpty() ? "file" : n;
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

    private static void copy(File src, File dst) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private String humanSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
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
          .append("th{background:#fafbfc;color:#666;font-weight:600}")
          .append("a{color:#2f81f7;text-decoration:none}tr:last-child td{border-bottom:0}")
          .append(".bar{height:6px;background:#e5e7eb;border-radius:3px;overflow:hidden;margin-top:10px;display:none}")
          .append(".bar i{display:block;height:100%;width:0;background:#2f81f7;transition:width .15s}")
          .append("</style></head><body>")
          .append("<h2>局域网快传</h2><div class='sub'>手机 ↔ 电脑，不限速，不过服务器</div>")
          .append("<form id='f' method='post' enctype='multipart/form-data'>")
          .append("<div id='drop'>把文件拖到这里，或 <u>点我选择</u>")
          .append("<input id='inp' type='file' name='files' multiple style='display:none'></div>")
          .append("<div class='bar' id='bar'><i></i></div>")
          .append("</form>");

        List<File> files = new ArrayList<>();
        File[] arr = dir.listFiles();
        if (arr != null) {
            for (File f : arr) if (f.isFile()) files.add(f);
        }
        files.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));

        sb.append("<table><tr><th>文件名</th><th>大小</th><th>时间</th></tr>");
        if (files.isEmpty()) {
            sb.append("<tr><td colspan='3' style='color:#999'>还没有文件</td></tr>");
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            for (File f : files) {
                String enc = enc(f.getName());
                sb.append("<tr><td><a href='/f/").append(enc).append("'>")
                  .append(esc(f.getName())).append("</a></td><td>")
                  .append(humanSize(f.length())).append("</td><td>")
                  .append(fmt.format(new Date(f.lastModified()))).append("</td></tr>");
            }
        }
        sb.append("</table><div class='sub' style='margin-top:14px'>保存位置：")
          .append(esc(dir.getAbsolutePath())).append("</div>");

        sb.append("<script>")
          .append("var d=document.getElementById('drop'),i=document.getElementById('inp'),")
          .append("f=document.getElementById('f'),b=document.getElementById('bar');")
          .append("d.onclick=function(){i.click()};")
          .append("i.onchange=function(){if(i.files.length){up()}};")
          .append("d.ondragover=function(e){e.preventDefault();d.className='on'};")
          .append("d.ondragleave=function(){d.className=''};")
          .append("d.ondrop=function(e){e.preventDefault();d.className='';")
          .append("i.files=e.dataTransfer.files;up()};")
          .append("function up(){")
          .append("var fd=new FormData();")
          .append("for(var k=0;k<i.files.length;k++){fd.append('files',i.files[k]);}")
          .append("var x=new XMLHttpRequest();x.open('POST','/');")
          .append("b.style.display='block';")
          .append("x.upload.onprogress=function(e){")
          .append("if(e.lengthComputable){b.firstChild.style.width=(e.loaded/e.total*100)+'%';}};")
          .append("x.onload=function(){location.href='/'};")
          .append("x.onerror=function(){alert('上传失败，检查网络');b.style.display='none'};")
          .append("x.send(fd);}")
          .append("</script></body></html>");
        return sb.toString();
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }
}
