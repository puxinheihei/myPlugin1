package com.atlassian.puxinheihei.ci;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.plugin.webfragment.contextproviders.AbstractJiraContextProvider;
import com.atlassian.jira.plugin.webfragment.model.JiraHelper;
import com.atlassian.jira.user.ApplicationUser;
import com.eclipsesource.json.JsonObject;
import java.util.HashMap;
import java.util.Map;

public final class IssuePanelContext extends AbstractJiraContextProvider {
    private final Builds builds;
    public IssuePanelContext(Builds builds) { this.builds = builds; }

    @Override public Map<String,Object> getContextMap(ApplicationUser user, JiraHelper helper) {
        Map<String,Object> model = new HashMap<>();
        if (!(helper.getContextParams().get("issue") instanceof Issue issue)
                || !Builds.browse(user,issue) || !builds.visible(issue)) return model;
        JsonObject data = builds.panel(issue,user);
        model.put("ciIssueId",issue.getId().toString());
        if (helper.getRequest()!=null)
            model.put("ciRoot",helper.getRequest().getContextPath()+"/plugins/servlet/myplugin-ci");
        String job = data.getString("job","");
        model.put("ciJob",job.isBlank() ? "尚未绑定" : job);
        model.put("ciCategory",data.getString("category",""));
        model.put("ciEmpty",data.getBoolean("edit",false) && data.get("jobs").asObject().isEmpty());
        if (!data.get("runs").asArray().isEmpty()) {
            JsonObject latest = data.get("runs").asArray().get(0).asObject();
            String status = switch (latest.getString("phase","")) {
                case "WAIT" -> "本地排队";
                case "QUEUE" -> "Jenkins 排队";
                case "RUNNING" -> "构建中";
                case "SENDING" -> "提交待确认";
                default -> latest.getString("result","未知");
            };
            model.put("ciLast",latest.getString("name","")+" · "+status);
        }
        return model;
    }
}
