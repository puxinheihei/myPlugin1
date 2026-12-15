package com.atlassian.puxinheihei.ci;

import com.atlassian.jira.plugin.webfragment.conditions.AbstractJiraCondition;
import com.atlassian.jira.plugin.webfragment.model.JiraHelper;
import com.atlassian.jira.user.ApplicationUser;
import com.atlassian.jira.issue.Issue;

public final class Visible extends AbstractJiraCondition {
    private final Builds builds;
    public Visible(Builds builds) { this.builds = builds; }
    @Override public boolean shouldDisplay(ApplicationUser user, JiraHelper helper) {
        return user != null && helper.getContextParams().get("issue") instanceof Issue issue && builds.visible(issue);
    }
}
