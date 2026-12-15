package com.atlassian.puxinheihei.ci;

import com.eclipsesource.json.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.servlet.http.HttpSession;

/** Server-rendered admin content. Forms also work without JavaScript. */
final class AdminPage {
    private static final String SESSION_KEY = AdminPage.class.getName()+".csrf";
    private static final List<String> CATEGORIES = List.of("集成","集成与测试","其他");
    private final String path;
    private final String token;
    private final StringBuilder out = new StringBuilder();

    AdminPage(String context, HttpSession session) {
        path = escape(context)+"/plugins/servlet/myplugin-ci";
        synchronized (session) {
            if (session.getAttribute(SESSION_KEY)==null)
                session.setAttribute(SESSION_KEY,UUID.randomUUID().toString());
            token = (String)session.getAttribute(SESSION_KEY);
        }
    }

    boolean valid(String submitted) { return token.equals(submitted); }

    private static String escape(String value) {
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
            .replace("\"","&quot;").replace("'","&#39;");
    }

    String render(JsonObject data, String message, boolean fragment) {
        if (!fragment) {
            out.append("""
                <!doctype html><html lang="zh-CN"><head>
                <meta charset="utf-8">
                <meta name="decorator" content="atl.admin">
                <meta name="admin.active.section" content="admin_plugins_menu/upm_section">
                <meta name="admin.active.tab" content="ci-settings-link">
                <title>Plugin FOR Jenkins</title>
                """);
            out.append("<link rel=\"stylesheet\" href=\"").append(path).append("/admin-style\">")
                .append("<script defer src=\"").append(path).append("/admin-script\"></script></head><body>");
        }
        out.append("<div id=\"ci-management\"><h1>Plugin FOR Jenkins</h1>")
            .append("<div class=\"ci-message\" role=\"status\">").append(escape(message)).append("</div>");
        out.append("<h2>Jenkins 连接</h2>");
        form("connect","");
        out.append("<div class=\"ci-connection\"><label>Jenkins 根地址<input type=\"url\" name=\"url\" required value=\"")
            .append(escape(data.getString("base",""))).append("\"></label>")
            .append("<label>用户 ID<input name=\"account\" required value=\"")
            .append(escape(data.getString("account",""))).append("\"></label>")
            .append("<label>API Token<input type=\"password\" name=\"token\" autocomplete=\"new-password\" ")
            .append(data.getBoolean("configured",false) ? "placeholder=\"已保存，留空保留原令牌\"" : "required")
            .append("></label></div><p>推荐 HTTPS。更换地址或账号需要重新填写令牌。</p>");
        out.append("<p>更换 Jenkins 地址并验证成功后，将自动清空旧 Job 列表和 Issue 绑定。地址不变时更新 Token 会保留原配置。</p>");
        out.append("<button type=\"submit\" class=\"aui-button aui-button-primary\">验证并保存连接</button></form>");
        Map<String,String> projects = new LinkedHashMap<>();
        Map<String,JsonObject> types = new HashMap<>();
        Set<String> enabled = new HashSet<>();
        for (JsonValue item : data.get("projects").asArray()) enabled.add(item.asString());
        for (JsonValue item : data.get("all").asArray()) {
            JsonObject p = item.asObject();
            projects.put(p.getString("id",""),p.getString("label",""));
            types.put(p.getString("id",""),p.get("types").asObject());
        }
        out.append("<h2>项目白名单</h2><p>拖动项目或点击启用、移出。更改立即保存，移出会隐藏该项目所有 Issue 的面板，保留原绑定。</p>");
        board("project","搜索项目关键字（Key）");
        for (String target : List.of("no","yes")) {
            boolean on = target.equals("yes");
            column(target,on ? "已启用" : "未启用",on ? enabled.stream().filter(projects::containsKey).count()
                : projects.keySet().stream().filter(id -> !enabled.contains(id)).count());
            projects.forEach((id,label)->{
                if (enabled.contains(id)==on) {
                    item("project",id,label);
                    move(on ? "no" : "yes",on ? "移出" : "启用");
                    if (on) typeEditor(id,types.get(id),data.get("types").asObject().get(id));
                    out.append("</form>");
                }
            });
            endColumn();
        }
        out.append("</div></div><h2>Jenkins Job 分类</h2>");
        JsonObject jobs = data.get("jobs").asObject();
        JsonArray catalog = data.get("catalog").asArray();
        long synced = data.getLong("synced",0);
        form("sync","");
        out.append("<button type=\"submit\" class=\"aui-button aui-button-primary\">同步 Jenkins Job</button> ")
            .append("<span>").append(synced==0 ? "尚未同步" : "上次同步 " +
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"))
                    .format(Instant.ofEpochMilli(synced))+"（北京时间）")
            .append(" · 已添加 ").append(jobs.size()).append(" 个 Job</span></form>")
            .append("<details data-editor=\"catalog\"><summary>全部 Jenkins Job（").append(catalog.size())
            .append("）</summary><ul>");
        for (JsonValue v : catalog) {
            String name = v.asString();
            out.append("<li>").append(escape(name)).append(" · ").append(escape(jobs.getString(name,"未添加"))).append("</li>");
        }
        out.append("</ul></details><p>同步仅刷新候选列表。添加到分类后，用户才能在 Issue 中选择该任务。移出不会删除 Jenkins 任务。</p>");
        board("category","搜索已添加Job");
        for (String category : CATEGORIES) {
            List<String> names = jobs.names().stream().filter(n->category.equals(jobs.getString(n,""))).toList();
            column(category,category,names.size());
            form("add",null);
            out.append("<select required name=\"key\" aria-label=\"添加到").append(category)
                .append("\"><option value=\"\">选择未添加的 Job</option>");
            for (JsonValue v : catalog) if (jobs.get(v.asString())==null) {
                String name = escape(v.asString());
                out.append("<option value=\"").append(name).append("\">").append(name).append("</option>");
            }
            out.append("</select>");
            move(category,"添加");
            out.append("</form>");
            for (String name : names) {
                item("category",name,name);
                for (String dest : CATEGORIES) if (!dest.equals(category)) move(dest,"移动到"+dest);
                move("unpublish","移出");
                out.append("</form>");
            }
            endColumn();
        }
        out.append("</div></div></div>");
        if (!fragment) out.append("</body></html>");
        return out.toString();
    }

    private void typeEditor(String project, JsonObject types, JsonValue rule) {
        out.append("<details data-editor=\"types-").append(escape(project))
            .append("\"><summary>编辑问题类型 · ").append(rule==null ? "全部" : "仅选中类型")
            .append("</summary><p>拖动或勾选问题类型后保存。全部取消后保存将隐藏所有类型。</p>");
        for (JsonObject.Member type : types) {
            out.append("<label><input type=\"checkbox\" name=\"typeId\" value=\"")
                .append(escape(type.getName())).append("\"");
            if (rule==null || rule.asArray().values().contains(Json.value(type.getName()))) out.append(" checked");
            out.append("> ").append(escape(type.getValue().asString())).append("</label>");
        }
        move("types","保存所选类型");
        move("allTypes","恢复全部类型");
        out.append("</details>");
    }

    private void board(String kind,String label) {
        out.append("<div class=\"ci-board\" data-kind=\"").append(kind)
            .append("\"><input hidden type=\"search\" aria-label=\"").append(label)
            .append("\" placeholder=\"").append(label).append("\"><div class=\"ci-columns\">");
    }

    private void column(String value,String name,long count) {
        out.append("<section data-target=\"").append(value).append("\"><h3>").append(name)
            .append(" <span class=\"aui-badge\">").append(count).append("</span></h3><div class=\"ci-items\">");
    }

    private void endColumn() {
        out.append("<div class=\"ci-drop\">拖到这里</div></div></section>");
    }

    private void form(String action,String key) {
        out.append("<form method=\"post\" action=\"").append(path)
            .append("/admin\" accept-charset=\"UTF-8\"><input type=\"hidden\" name=\"csrf\" value=\"").append(token)
            .append("\"><input type=\"hidden\" name=\"ciAction\" value=\"").append(action)
            .append("\">");
        if (key!=null) out.append("<input type=\"hidden\" name=\"key\" value=\"").append(escape(key)).append("\">");
    }

    private void item(String action,String key,String label) {
        form(action,key);
        out.append("<span class=\"ci-label\">").append(escape(label)).append("</span>");
    }

    private void move(String value,String label) {
        out.append("<button class=\"aui-button aui-button-link\" type=\"submit\" name=\"value\" value=\"")
            .append(value).append("\">").append(label).append("</button>");
    }
}
