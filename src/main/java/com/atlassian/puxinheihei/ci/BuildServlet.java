package com.atlassian.puxinheihei.ci;

import com.atlassian.jira.component.ComponentAccessor;
import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.user.ApplicationUser;
import com.eclipsesource.json.JsonObject;
import javax.servlet.http.*;
import java.io.*;
import java.util.UUID;
import java.util.logging.Logger;

public final class BuildServlet extends HttpServlet {
    private static final Logger LOG = Logger.getLogger(BuildServlet.class.getName());
    private final Builds builds;
    public BuildServlet(Builds builds) { this.builds = builds; }

    @Override protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
        handle(req,res,false);
    }

    @Override protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
        handle(req,res,true);
    }

    private void handle(HttpServletRequest req, HttpServletResponse res, boolean write) throws IOException {
        req.setCharacterEncoding("UTF-8");
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control","no-store");
        res.setHeader("X-Content-Type-Options","nosniff");
        res.setHeader("X-Frame-Options","SAMEORIGIN");
        ApplicationUser actor = ComponentAccessor.getJiraAuthenticationContext().getLoggedInUser();
        String path = String.valueOf(req.getPathInfo());
        String trace = UUID.randomUUID().toString().substring(0,8);
        String log = "[Plugin FOR Jenkins] " + trace + " ";
        res.setHeader("X-CI-Trace",trace);
        if (write && "/admin".equals(path)) LOG.info(log+"admin POST received");
        try {
            if (actor==null) {
                LOG.warning(log+"authentication missing");
                error(res,403,"Jira 未识别登录会话，请重新登录");
                return;
            }
            if (write && "cross-site".equals(req.getHeader("Sec-Fetch-Site"))) {
                LOG.warning(log+"cross-site POST rejected");
                error(res,403,"请求来自其他站点，请从 Jira 管理页操作");
                return;
            }
            if (!write) {
                switch (path) {
                    case "/admin-script" -> { resource(res,"/admin.js","application/javascript"); return; }
                    case "/issue-panel" -> { resource(res,"/issue-panel.js","application/javascript"); return; }
                    case "/admin-style" -> { resource(res,"/admin.css","text/css"); return; }
                }
            }
            if ("/admin".equals(path)) {
                if (!Builds.admin(actor)) {
                    LOG.warning(log+"global administrator permission denied");
                    error(res,403,"当前账号缺少 Jira 全局管理权限");
                    return;
                }
                admin(req,res,actor,write,log);
                return;
            }
            if (write && !"1".equals(req.getHeader("X-CI-Request"))) throw new SecurityException();
            String action = req.getParameter("action");
            String key = req.getParameter("key");
            String value = req.getParameter("value");
            if (write && (action==null || key==null || value==null)) throw new IllegalArgumentException();
            JsonObject data;
            if ("/panel".equals(path)) {
                Issue issue = ComponentAccessor.getIssueManager().getIssueObject(Long.valueOf(req.getParameter("id")));
                if (!Builds.browse(actor,issue) || !builds.visible(issue)) throw new SecurityException();
                if (write) {
                    switch (action) {
                        case "build" -> builds.enqueue(issue,actor,key);
                        case "bind","release" -> builds.change(issue,actor,key,value,action.equals("release"));
                        default -> throw new IllegalArgumentException();
                    }
                }
                data = builds.panel(issue,actor);
            } else { res.sendError(404); return; }
            res.setContentType("application/json;charset=UTF-8");
            res.getWriter().write(data.toString());
        } catch (SecurityException e) {
            LOG.warning(log+"operation permission denied");
            error(res,403,"无权限、绑定已变更或项目未启用");
        } catch (IllegalArgumentException e) {
            error(res,400,e.getMessage()==null ? "请求参数无效" : e.getMessage());
        } catch (Jenkins.Failure e) {
            error(res,502,e.getMessage());
        } catch (Exception e) {
            LOG.warning(log+"request failed: "+e.getClass().getName());
            error(res,500,"操作失败，请检查连接与存储：" + e.getClass().getSimpleName());
        }
    }

    private void admin(HttpServletRequest req,HttpServletResponse res,ApplicationUser actor,boolean write,String log)
            throws IOException {
        AdminPage page = new AdminPage(req.getContextPath(),req.getSession());
        boolean fragment = "1".equals(req.getHeader("X-CI-Fragment"));
        String message = "";
        if (write) {
            String csrf = req.getParameter("csrf");
            if (!page.valid(csrf)) {
                LOG.warning(log+(csrf==null?"CSRF field missing":"CSRF session mismatch"));
                error(res,403,"管理页会话校验失败，请刷新管理页面后重试");
                return;
            }
            String action = req.getParameter("ciAction");
            String operation = switch (String.valueOf(action)) {
                case "connect","sync","project","category","add" -> action;
                default -> "unknown";
            };
            LOG.info(log+"admin checks passed, operation="+operation);
            String key = req.getParameter("key");
            String value = req.getParameter("value");
            try {
                if ("connect".equals(action)) {
                    builds.connect(req.getParameter("url"),req.getParameter("account"),
                        req.getParameter("token"),actor);
                    message = "连接验证通过，配置已保存";
                } else if ("sync".equals(action)) {
                    builds.sync();
                    message = "候选列表已更新，请在下方分类中选择并添加 Job";
                } else if ("project".equals(action) && ("types".equals(value) || "allTypes".equals(value))) {
                    builds.types(key,req.getParameterValues("typeId"),"allTypes".equals(value),actor);
                    message = "更改已保存，刷新对应 Issue 即可看到效果";
                } else {
                    if (key==null || value==null || !("category".equals(action) || "add".equals(action) ||
                        ("project".equals(action) && ("yes".equals(value) || "no".equals(value)))))
                        throw new IllegalArgumentException("无效操作");
                    if ("category".equals(action) && "unpublish".equals(value)) action = "unpublish";
                    builds.configure(action,key,value,actor);
                    message = "更改已保存";
                }
            } catch (Jenkins.Failure e) {
                LOG.warning(log+operation+" failed");
                message = ("connect".equals(action) ? "连接设置失败，原配置已保留。" : "同步失败，原列表已保留。") + e.getMessage();
            } catch (IllegalArgumentException | IOException e) {
                LOG.warning(log+operation+" failed: "+e.getClass().getName());
                message = "操作失败，请检查配置、连接和写入权限。" + e.getClass().getSimpleName();
            }
            if (message.contains("失败")) message += " · 请求号 " + res.getHeader("X-CI-Trace");
            else LOG.info(log+operation+" completed");
            if (!fragment && message.startsWith("更改")) {
                res.sendRedirect(req.getContextPath()+"/plugins/servlet/myplugin-ci/admin");
                return;
            }
        }
        res.setContentType(fragment ? "text/plain;charset=UTF-8" : "text/html;charset=UTF-8");
        res.getWriter().write(page.render(builds.settings(),message,fragment));
    }

    private void resource(HttpServletResponse res,String file,String mime) throws IOException {
        res.setContentType(mime);
        try (InputStream in = getClass().getResourceAsStream("/ci"+file)) {
            if (in==null) { res.sendError(404); return; }
            in.transferTo(res.getOutputStream());
        }
    }

    private void error(HttpServletResponse res,int code,String message) throws IOException {
        res.setStatus(code);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write(new JsonObject().add("error",message).toString());
    }
}
