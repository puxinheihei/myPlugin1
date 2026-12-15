package com.atlassian.puxinheihei.ci;

import com.atlassian.jira.plugin.webfragment.conditions.AbstractJiraCondition;
import com.atlassian.jira.plugin.webfragment.model.JiraHelper;
import com.atlassian.jira.user.ApplicationUser;
import com.atlassian.jira.issue.Issue;

public final class Admin extends AbstractJiraCondition {
    
    @Override public boolean shouldDisplay(ApplicationUser user, JiraHelper helper) {
        return Builds.admin(user);
    }
}
