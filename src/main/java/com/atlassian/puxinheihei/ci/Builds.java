package com.atlassian.puxinheihei.ci;

import com.atlassian.jira.component.ComponentAccessor;
import com.atlassian.jira.config.util.JiraHome;
import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.permission.GlobalPermissionKey;
import com.atlassian.jira.permission.ProjectPermissions;
import com.atlassian.jira.security.GlobalPermissionManager;
import com.atlassian.jira.user.ApplicationUser;
import com.atlassian.jira.util.thread.JiraThreadLocalUtil;
import com.eclipsesource.json.*;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

public final class Builds {
    private static final Logger LOG = Logger.getLogger(Builds.class.getName());
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jira-jenkins-poller");
        t.setDaemon(true);
        return t;
    });
    private volatile Jenkins api;
    private Path file;
    private JsonObject state;
    private boolean stopped;

    public synchronized void start() throws IOException {
        file = ComponentAccessor.getComponent(JiraHome.class).getLocalHome().toPath().resolve("myplugin-ci.json");
        state = Files.exists(file) ? Json.parse(Files.readString(file)).asObject() :
            new JsonObject().add("base", "").add("projects", new JsonArray())
                .add("jobs", new JsonObject()).add("links", new JsonObject()).add("runs", new JsonArray());
        if (state.get("secret")!=null) {
            String base = state.getString("base",""), user = state.getString("account","");
            try {
                api = new Jenkins(base,user,TokenStore.transform(file,base,user,state.getString("secret",""),false),null);
            } catch (IOException e) {
                LOG.warning("Jenkins 凭据读取失败，请在管理端重新配置");
            }
        }
        if (state.get("types")==null) state.add("types",new JsonObject());
        if (state.get("catalog")==null) {
            JsonArray catalog = new JsonArray();
            Set<String> bound = new HashSet<>();
            for (JsonObject.Member link : state.get("links").asObject()) bound.add(link.getValue().asString());
            JsonObject selected = new JsonObject();
            for (JsonObject.Member m : jobs()) {
                catalog.add(m.getName());
                if (bound.contains(m.getName()) || !"其他".equals(m.getValue().asString()))
                    selected.add(m.getName(),m.getValue());
            }
            state.add("catalog",catalog).set("jobs",selected);
        }
        timer.scheduleWithFixedDelay(this::poll, 5, 8, TimeUnit.SECONDS);
    }

    public void stop() {
        synchronized (this) { stopped = true; }
        timer.shutdownNow();
    }

    // Keep the previous snapshot available to readers if a write fails.
    private synchronized void save(JsonObject next) throws IOException {
        if (stopped) throw new IOException("Stopped");
        Path tmp = file.resolveSibling("myplugin-ci.json.tmp");
        Files.writeString(tmp, next.toString());
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        state = next;
    }

    static boolean admin(ApplicationUser user) {
        return user != null && ComponentAccessor.getComponent(GlobalPermissionManager.class)
            .hasPermission(GlobalPermissionKey.ADMINISTER, user);
    }

    static boolean browse(ApplicationUser u, Issue i) {
        return u != null && i != null && ComponentAccessor.getPermissionManager()
            .hasPermission(ProjectPermissions.BROWSE_PROJECTS, i, u);
    }

    static boolean allowed(ApplicationUser u, Issue i) {
        return browse(u,i) && u.isActive() && ComponentAccessor.getPermissionManager()
            .hasPermission(ProjectPermissions.ADD_COMMENTS, i, u) && ComponentAccessor.getPermissionManager()
            .hasPermission(ProjectPermissions.EDIT_ISSUES, i, u);
    }

    public synchronized boolean visible(Issue i) {
        if (state==null || i==null) return false;
        String project = i.getProjectId().toString();
        if (!state.get("projects").asArray().values().contains(Json.value(project))) return false;
        JsonValue types = state.get("types").asObject().get(project);
        return types==null || types.asArray().values().contains(Json.value(i.getIssueTypeId()));
    }

    private static String binding(Issue i) { return i.getProjectId() + "/" + i.getId(); }
    private String linked(Issue i) { return state.get("links").asObject().getString(binding(i), ""); }
    private JsonObject jobs() { return state.get("jobs").asObject(); }
    private JsonArray runs() { return state.get("runs").asArray(); }
    private static String job(JsonObject r) { return r.getString("job",""); }
    private static String phase(JsonObject r) { return r.getString("phase",""); }
    private static String id(JsonObject r) { return r.getString("id",""); }
    private static boolean active(JsonObject r) { return !phase(r).equals("DONE"); }

    synchronized JsonObject panel(Issue i, ApplicationUser u) {
        if (!browse(u,i) || !visible(i)) throw new SecurityException();
        String name = linked(i);
        JsonArray history = new JsonArray();
        int completed = 0, personal = 0;
        for (int n = runs().size()-1; n >= 0; n--) {
            JsonObject r = runs().get(n).asObject();
            if (!binding(i).equals(r.getString("binding",""))) continue;
            boolean mine = u.getKey().equals(r.getString("user",""));
            if (!active(r)) {
                if (mine) personal++;
                if (++completed>10 && (!mine || personal>10)) continue;
            }
            history.add(new JsonObject(r).set("mine",mine));
        }
        boolean edit = ComponentAccessor.getPermissionManager().hasPermission(ProjectPermissions.EDIT_ISSUES,i,u);
        return new JsonObject().add("job",name).add("category",jobs().getString(name,""))
            .add("jobs",edit ? jobs() : new JsonObject()).add("edit",edit)
            .add("admin",admin(u)).add("can",api!=null && allowed(u,i) && jobs().get(name)!=null).add("runs",history);
    }

    synchronized JsonObject settings() {
        JsonArray projects = new JsonArray();
        ComponentAccessor.getProjectManager().getProjectObjects().forEach(p -> {
            String id = p.getId().toString();
            JsonObject types = new JsonObject();
            if (state.get("projects").asArray().values().contains(Json.value(id)))
                p.getIssueTypes().forEach(t -> types.add(t.getId(), t.getName()));
            projects.add(new JsonObject().add("id",id).add("label",p.getKey()).add("types",types));
        });
        return new JsonObject().add("base",state.getString("base","")).add("account",state.getString("account",""))
            .add("configured",api!=null).add("projects",state.get("projects")).add("jobs",jobs())
            .add("types",state.get("types")).add("catalog",state.get("catalog"))
            .add("synced",state.getLong("synced",0)).add("all",projects);
    }

    void connect(String url,String account,String token,ApplicationUser actor) throws IOException {
        if (!admin(actor)) throw new SecurityException();
        if (url==null || account==null || token==null) throw new Jenkins.Failure("连接参数不完整");
        Jenkins previous = api;
        Jenkins candidate = new Jenkins(url,account,token,previous);
        candidate.verify();
        synchronized (this) {
            if (previous!=api) throw new Jenkins.Failure("配置已被修改，请刷新后重试");
            JsonObject next = new JsonObject(state);
            boolean changed = !candidate.base.equals(state.getString("base",""));
            if (changed) {
                for (JsonValue v : runs()) {
                    JsonObject r = v.asObject();
                    if (active(r) || !r.getBoolean("posted",false))
                        throw new Jenkins.Failure("还有未完成的构建或待回写评论，暂不能切换服务器");
                }
                next.set("jobs",new JsonObject()).set("catalog",new JsonArray())
                    .set("links",new JsonObject()).set("synced",0);
            }
            save(next.set("base",candidate.base).set("account",candidate.account())
                .set("secret",candidate.encrypted(file)));
            api = candidate;
        }
    }

    void sync() throws IOException {
        Jenkins client = api;
        if (client==null) throw new Jenkins.Failure("请先配置 Jenkins 连接");
        Set<String> names = client.sync();
        synchronized (this) {
            if (client!=api) throw new Jenkins.Failure("连接已变化，请重新同步");
            JsonArray catalog = new JsonArray();
            JsonObject selected = new JsonObject();
            for (String name : names) {
                catalog.add(name);
                if (jobs().get(name)!=null) selected.add(name,jobs().get(name));
            }
            save(new JsonObject(state).set("catalog",catalog).set("jobs",selected).set("synced",System.currentTimeMillis()));
        }
    }

    synchronized void types(String project, String[] ids, boolean all, ApplicationUser actor) throws IOException {
        if (!admin(actor)) throw new SecurityException();
        var p = ComponentAccessor.getProjectManager().getProjectObj(Long.valueOf(project));
        if (p==null || !state.get("projects").asArray().values().contains(Json.value(project)))
            throw new IllegalArgumentException("请先启用项目");
        JsonObject rules = new JsonObject(state.get("types").asObject());
        if (all) rules.remove(project);
        else {
            Set<String> wanted = ids==null ? new HashSet<>() : new HashSet<>(Arrays.asList(ids));
            JsonArray selected = new JsonArray();
            for (var type : p.getIssueTypes()) if (wanted.remove(type.getId())) selected.add(type.getId());
            if (!wanted.isEmpty()) throw new IllegalArgumentException("项目问题类型已变动，请重新选择");
            rules.set(project,selected);
        }
        save(new JsonObject(state).set("types",rules));
    }

    synchronized void configure(String action, String key, String value, ApplicationUser actor) throws IOException {
        if (!admin(actor)) throw new SecurityException();
        JsonObject next = new JsonObject(state);
        switch (action) {
            case "project" -> {
                JsonArray list = new JsonArray();
                for (JsonValue p : state.get("projects").asArray()) if (!key.equals(p.asString())) list.add(p);
                if ("yes".equals(value)) {
                    if (ComponentAccessor.getProjectManager().getProjectObj(Long.valueOf(key)) == null)
                        throw new IllegalArgumentException("项目不存在");
                    list.add(key);
                }
                next.set("projects",list);
            }
            case "add","category" -> {
                if (!state.get("catalog").asArray().values().contains(Json.value(key)) ||
                    ("add".equals(action) != (jobs().get(key)==null)) ||
                    !Set.of("集成","集成与测试","其他").contains(value))
                    throw new IllegalArgumentException("分类或 Job 无效");
                next.set("jobs",new JsonObject(jobs()).set(key,value));
            }
            case "unpublish" -> {
                JsonObject selected = new JsonObject(jobs());
                selected.remove(key);
                next.set("jobs",selected);
            }
            default -> throw new IllegalArgumentException();
        }
        save(next);
    }

    synchronized void change(Issue i, ApplicationUser actor, String expected, String value, boolean release) throws IOException {
        if (!browse(actor,i) || !visible(i)) throw new SecurityException();
        if (release) {
            JsonObject r = find(value);
            if (!admin(actor) || r==null || !binding(i).equals(r.getString("binding",""))) throw new SecurityException();
            if (!Set.of("SENDING","QUEUE","RUNNING").contains(phase(r)) || r.get("error")==null || busy.contains(value))
                throw new IllegalArgumentException("当前不可解除，请刷新后重试");
            finish(new JsonObject(r),"管理员已停止跟踪，结果未知");
            return;
        }
        if (!ComponentAccessor.getPermissionManager().hasPermission(ProjectPermissions.EDIT_ISSUES,i,actor))
            throw new SecurityException();
        if (!linked(i).equals(expected)) throw new IllegalArgumentException("其他用户已修改绑定，请刷新");
        for (JsonValue v : runs()) {
            JsonObject r = v.asObject();
            if (active(r) && binding(i).equals(r.getString("binding","")))
                throw new IllegalArgumentException("请等待当前 Issue 的全部构建结束");
        }
        JsonObject links = new JsonObject(state.get("links").asObject());
        if (value.isEmpty()) links.remove(binding(i));
        else if (jobs().get(value)!=null) links.set(binding(i),value);
        else throw new IllegalArgumentException("Job 不存在，请重新同步");
        save(new JsonObject(state).set("links",links));
    }

    synchronized void enqueue(Issue i, ApplicationUser u, String expected) throws IOException {
        if (api==null) throw new IllegalArgumentException("请联系管理员配置 Jenkins");
        if (!allowed(u,i) || !visible(i) || !linked(i).equals(expected) || jobs().get(expected)==null)
            throw new SecurityException();
        int pending = 0;
        for (JsonValue v : runs()) {
            JsonObject r = v.asObject();
            if (active(r)) {
                pending++;
                if (r.getString("user","").equals(u.getKey()) && binding(i).equals(r.getString("binding","")))
                    throw new IllegalArgumentException("你已有一个未完成的请求");
            }
        }
        if (pending >= 100) throw new IllegalArgumentException("队列已满");
        JsonObject r = new JsonObject().add("id",UUID.randomUUID().toString()).add("user",u.getKey())
            .add("name",u.getName()).add("issue",i.getId()).add("binding",binding(i)).add("key",i.getKey())
            .add("job",expected).add("phase","WAIT").add("time",System.currentTimeMillis());
        save(new JsonObject(state).set("runs",new JsonArray(runs()).add(r)));
    }

    private synchronized JsonObject find(String request) {
        for (JsonValue v : runs()) if (id(v.asObject()).equals(request)) return v.asObject();
        return null;
    }

    private synchronized void update(JsonObject r) throws IOException {
        JsonArray list = new JsonArray(runs());
        for (int i=0; i<list.size(); i++) {
            if (id(list.get(i).asObject()).equals(id(r))) {
                list.set(i,r);
                break;
            }
        }
        for (int i=0; list.size()>300 && i<list.size();) {
            JsonObject old = list.get(i).asObject();
            if (!active(old) && old.getBoolean("posted",false)) list.remove(i);
            else i++;
        }
        save(new JsonObject(state).set("runs",list));
    }

    private final Set<String> busy = new HashSet<>();
    private synchronized List<JsonObject> heads() {
        List<JsonObject> work = new ArrayList<>();
        if (api==null) return work;
        Set<String> seen = new HashSet<>();
        for (JsonValue v : runs()) {
            JsonObject r = v.asObject();
            if (active(r) ? seen.add(job(r)) : !r.getBoolean("posted",false)
                && r.getLong("retry",0)<=System.currentTimeMillis()) work.add(r);
        }
        return work;
    }

    private void poll() {
        try {
            JiraThreadLocalUtil locals = ComponentAccessor.getComponent(JiraThreadLocalUtil.class);
            locals.preCall();
            try {
                for (JsonObject snapshot : heads()) {
                    String request = id(snapshot);
                    synchronized (this) {
                        if (stopped) return;
                        if (find(request)!=snapshot) continue;
                        busy.add(request);
                    }
                    try { advance(new JsonObject(snapshot)); }
                    catch (Exception e) {
                        JsonObject current = new JsonObject(find(request));
                        String error = e instanceof Jenkins.Failure ? e.getMessage() : e.getClass().getSimpleName();
                        if (!active(current)) current.set("retry",System.currentTimeMillis()+300000);
                        if (!error.equals(current.getString("error","")) || !active(current))
                            update(current.set("error",error));
                    } finally { synchronized (this) { busy.remove(request); } }
                }
            } finally { locals.postCall(); }
        } catch (Exception e) { LOG.log(Level.WARNING,"Jenkins poll failed",e); }
    }

    private void finish(JsonObject r, String result) throws IOException {
        r.remove("error");
        update(r.set("phase","DONE").set("result",result).set("ended",System.currentTimeMillis()));
    }

    private void advance(JsonObject r) throws IOException {
        String name = job(r);
        r.remove("error");
        switch (phase(r)) {
            case "WAIT" -> {
                Issue i = ComponentAccessor.getIssueManager().getIssueObject(r.getLong("issue",0));
                ApplicationUser u = ComponentAccessor.getUserManager().getUserByKey(r.getString("user",""));
                synchronized (this) {
                    if (!allowed(u,i) || !visible(i) || !binding(i).equals(r.getString("binding",""))
                        || !name.equals(linked(i)) || jobs().get(name)==null) {
                        finish(r,"权限或配置已变化，未提交");
                        return;
                    }
                    // Persist before POST. Never repeat an ambiguous submission after a restart.
                    update(new JsonObject(r).set("phase","SENDING").set("key",i.getKey()));
                }
                String queue;
                try {
                    queue = api.submit(name);
                } catch (Jenkins.Failure e) {
                    if (e instanceof Jenkins.AuthenticationFailure) {
                        finish(r,"未提交：Jenkins API Token 认证失败，请联系管理员检查账号与令牌");
                        return;
                    }
                    if (e.getMessage().startsWith("Jenkins HTTP 403") ||
                        e.getMessage().matches("Jenkins HTTP (400|401|403|404|405|409|422|429)") ||
                        e.getMessage().startsWith("缺少") || e.getMessage().contains("格式错误")) {
                        finish(r,"未提交：" + e.getMessage());
                        return;
                    }
                    throw e;
                }
                update(r.set("key",i.getKey()).set("phase","QUEUE").set("queue",queue));
            }
            case "SENDING" -> {
                if (find(id(r)).get("error")==null) update(r.set("error","提交中断，请核对 Jenkins"));
            }
            case "QUEUE" -> {
                String q = r.getString("queue","");
                JsonObject item;
                try { item = api.read("/queue/item/"+q,"cancelled,executable[number]"); }
                catch (Jenkins.Failure e) {
                    if (!"Jenkins HTTP 404".equals(e.getMessage())) throw e;
                    for (JsonValue b : api.read(api.job(name),"builds[number,queueId]{0,100}").get("builds").asArray()) {
                        if (b.asObject().getLong("queueId",-1)==Long.parseLong(q)) {
                            running(r,b.asObject());
                            return;
                        }
                    }
                    throw e;
                }
                if (item.getBoolean("cancelled",false)) finish(r,"CANCELLED");
                else if (item.get("executable") instanceof JsonObject build) running(r,build);
                else if (find(id(r)).get("error")!=null) update(r);
            }
            case "RUNNING" -> {
                JsonObject b = api.read(api.job(name)+"/"+r.getInt("number",0),"building,result,queueId,timestamp,duration");
                if (b.getLong("queueId",-1)!=Long.parseLong(r.getString("queue","")))
                    throw new Jenkins.Failure("队列编号不匹配");
                long start = b.getLong("timestamp",0);
                if (start>0) r.set("buildStart",start);
                boolean notifyStart = start>0 && !r.getBoolean("startPosted",false);
                if (notifyStart) {
                    try { comment(r,true); }
                    catch (Exception e) { LOG.warning("开始构建评论待重试 "+id(r)); }
                }
                if (!b.getBoolean("building",true) && b.get("result")!=null && b.get("result").isString()) {
                    long duration = b.getLong("duration",-1);
                    if (start>0 && duration>=0) r.set("buildEnd",start+duration);
                    finish(r,b.get("result").asString());
                } else if (notifyStart || find(id(r)).get("error")!=null || start!=find(id(r)).getLong("buildStart",0)) update(r);
            }
            case "DONE" -> {
                if (r.getLong("buildStart",0)>0 && !r.getBoolean("startPosted",false)) comment(r,true);
                comment(r,false);
            }
        }
    }

    private void running(JsonObject r, JsonObject build) throws IOException {
        int number = build.get("number").asInt();
        update(r.set("phase","RUNNING").set("number",number).set("url",api.base+api.job(job(r))+"/"+number+"/"));
    }

    private static final DateTimeFormatter COMMENT_TIME = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));

    private static String commentTime(JsonObject r, String field) {
        long millis = r.getLong(field,0);
        return millis>0 ? COMMENT_TIME.format(Instant.ofEpochMilli(millis)) : "—";
    }

    private void comment(JsonObject r, boolean start) throws IOException {
        Issue i = ComponentAccessor.getIssueManager().getIssueObject(r.getLong("issue",0));
        ApplicationUser u = ComponentAccessor.getUserManager().getUserByKey(r.getString("user",""));
        if (i==null || !binding(i).equals(r.getString("binding",""))) {
            if (start) return;
            update(r.set("posted",true).set("error","Issue 已移动或删除，未评论"));
            return;
        }
        if (!browse(u,i) || !u.isActive() || !ComponentAccessor.getPermissionManager()
                .hasPermission(ProjectPermissions.ADD_COMMENTS,i,u)) throw new SecurityException();
        var comments = ComponentAccessor.getCommentManager();
        String address = r.get("number")==null ? "Jenkins 构建地址：未生成"
            : "Jenkins 构建地址（构建序号：#" + r.getInt("number",0) + "）：" + r.getString("url","");
        String summary = address + "\n任务：" + job(r) + "\n发起人：" + r.getString("name","")
            + (start ? "\n开始排队时间：" + commentTime(r,"time")
                       + "\n开始构建时间：" + commentTime(r,"buildStart")
                     : "\n结果：" + r.getString("result","")
                       + "\n构建完成时间：" + commentTime(r,"buildEnd"));
        if (comments.getComments(i).stream().noneMatch(c -> c.getBody().startsWith("Jenkins / "+id(r))
                || (c.getCreated().getTime()>=r.getLong("time",0) && c.getBody().startsWith(summary)))) {
            String body = summary;
            if (!start && Set.of("FAILURE","UNSTABLE","ABORTED").contains(r.getString("result","")) && r.get("number")!=null) {
                body += "\nJenkins 控制台错误摘要：\n{noformat}\n"
                    + api.errorSummary(job(r),r.getInt("number",0)) + "\n{noformat}";
            }
            comments.create(i,u,body,true);
        }
        if (start) r.set("startPosted",true);
        else update(r.set("posted",true));
    }
}
