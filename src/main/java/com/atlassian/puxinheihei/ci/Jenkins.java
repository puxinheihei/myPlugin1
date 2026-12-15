package com.atlassian.puxinheihei.ci;

import com.eclipsesource.json.*;
import java.io.*;
import java.net.*;

import java.util.*;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Jenkins {
    final String base;
    private final String user;

    private final String token;

    Jenkins(String url, String account, String secret, Jenkins previous) throws Failure {
        base = url.strip().replaceAll("/+$","");
        user = account.strip();
        URI uri;
        try { uri = URI.create(base); }
        catch (IllegalArgumentException e) { throw new Failure("Jenkins 地址格式错误"); }
        if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null ||
            !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())))
            throw new Failure("请输入完整的 Jenkins HTTP 或 HTTPS 根地址");
        if (user.isBlank() || user.contains(":")) throw new Failure("请输入有效的 Jenkins 用户 ID");
        token = secret.isBlank() && previous!=null && previous.base.equals(base) && previous.user.equals(user)
            ? previous.token : secret.strip();
        if (token.isBlank()) throw new Failure("首次配置或更换地址、账号时请重新输入 API Token");
        if (token.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c) || c==34 || c==39))
            throw new Failure("API Token 包含空格、引号或控制字符，请只复制令牌值");
    }

    String account() {
        return user;
    }

    void verify() throws IOException {
        JsonObject identity = read("/whoAmI","authenticated,name");
        if (!identity.getBoolean("authenticated",false) || !user.equalsIgnoreCase(identity.getString("name","")))
            throw new Failure("Jenkins 未确认该账号身份，请检查用户 ID 和 API Token");
        read("","jobs[name]");
    }

    String encrypted(java.nio.file.Path file) throws IOException {
        return TokenStore.transform(file,base,user,token,true);
    }

    private static String encode(String s) { return URLEncoder.encode(s, UTF_8).replace("+", "%20"); }

    String job(String name) {
        StringBuilder path = new StringBuilder();
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) throw new IllegalArgumentException();
            path.append("/job/").append(encode(part));
        }
        return path.toString();
    }

    static class Failure extends IOException {
        Failure(String message) { super(message); }
    }
    static final class AuthenticationFailure extends Failure {
        AuthenticationFailure(String detail) { super(detail); }
    }

    private String request(String path, boolean submit) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(base + path).toURL().openConnection();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Authorization", "Basic " +
                Base64.getEncoder().encodeToString((user + ":" + token).getBytes(UTF_8)));
            if (submit) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(0);
                c.getOutputStream().close();
            }
            int code = c.getResponseCode();
            if (submit && code == 201) {
                Matcher m = Pattern.compile("/queue/item/([0-9]+)/?$").matcher(
                    Objects.toString(c.getHeaderField("Location"), ""));
                if (m.find()) return m.group(1);
            }
            if (code == 401) {

                String hint = token.length()==32
                    ? "读取到 32 位值，请核对是否复制了完整的新 API Token（通常 34 位）。"
                    : "请检查令牌是否被撤销、复制不完整或属于其他账号。请使用令牌值，不能填写令牌名称。";
                throw new AuthenticationFailure("Jenkins HTTP 401：用户 ID 与 API Token 未通过认证。账号：" + user + "。" + hint);
            }
            if (code == 403) throw new Failure("Jenkins HTTP 403：访问被拒绝，请检查 " +
                (submit ? "Job/Build 权限及 Jenkins 访问策略" : "Overall/Read 和 Job/Read 权限"));
            if (code != 200 || submit) throw new Failure("Jenkins HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                if (path.endsWith("/consoleText")) return summarize(in, token);
                byte[] data = in.readNBytes(4_000_001);
                if (data.length > 4_000_000) throw new Failure("Jenkins 响应过大");
                return new String(data, UTF_8);
            }
        } finally { c.disconnect(); }
    }

    JsonObject read(String path, String tree) throws IOException {
        return Json.parse(request(path + "/api/json?tree=" + encode(tree), false)).asObject();
    }

    Set<String> sync() throws IOException {
        Set<String> result = new TreeSet<>();
        Deque<String> folders = new ArrayDeque<>();
        folders.add("");
        int count = 0;
        while (!folders.isEmpty()) {
            if (++count > 200) throw new Failure("目录数量超过 200");
            String parent = folders.remove();
            for (JsonValue v : read(parent.isEmpty() ? "" : job(parent), "jobs[name,_class]").get("jobs").asArray()) {
                JsonObject item = v.asObject();
                String full = (parent.isEmpty() ? "" : parent + "/") + item.get("name").asString();
                String type = item.getString("_class", "");
                if (type.endsWith("Folder") || type.endsWith("MultiBranchProject")) folders.add(full);
                else result.add(full);
            }
        }
        return result;
    }

    String submit(String name) throws IOException {
        return request(job(name) + "/build", true);
    }

    String errorSummary(String name, int number) {
        try {
            return request(job(name) + "/" + number + "/consoleText", false);
        } catch (IOException | RuntimeException e) {
            return "未能读取控制台，请查看构建链接。";
        }
    }

    private static final Pattern ERROR = Pattern.compile(
        "(?i)\\b(error|fatal|failed|failure|exception|aborted|denied|not found|exit code|caused by)\\b|\\w+Exception:|错误|失败|异常");
    private static final Pattern SENSITIVE = Pattern.compile(
        "(?i)password|passwd|token|secret|credential|authorization|cookie|bearer|api[-_ ]?key|private key|密码|密钥|://\\S+@|[A-Za-z0-9_+/=-]{32,}");

    // Retain only a bounded tail. Never persist the raw console in Jira state.
    private static String summarize(InputStream in, String token) throws IOException {
        byte[] ring = new byte[65536];
        int pos = 0;
        boolean wrapped = false;
        long deadline = System.nanoTime() + 12_000_000_000L;
        while (System.nanoTime() < deadline) {
            int n = in.read(ring, pos, ring.length - pos);
            if (n < 0) break;
            pos += n;
            if (pos == ring.length) { pos = 0; wrapped = true; }
        }
        String text = new String(ring, 0, pos, UTF_8);
        if (wrapped) {
            text = new String(ring,pos,ring.length-pos,UTF_8) + text;
            int first = text.indexOf('\n');
            text = first < 0 ? "" : text.substring(first+1);
        }
        Deque<String> lines = new ArrayDeque<>();
        for (String raw : text.replaceAll("\\x1B\\[[0-9;]*[a-zA-Z]", "").split("\\R")) {
            String line = raw.strip();
            if (line.startsWith("Finished:") || line.startsWith("[Pipeline]") ||
                !ERROR.matcher(line).find() || SENSITIVE.matcher(line).find() || line.contains(token)) continue;
            line = line.replace('{','(').replace('}',')').replace('[','(').replace(']',')');
            lines.addLast(line.substring(0, Math.min(line.length(), 240)));
            if (lines.size()>6) lines.removeFirst();
        }
        return lines.isEmpty() ? "未找到可展示的错误行，请查看构建链接。" : String.join("\n",lines);
    }
}
