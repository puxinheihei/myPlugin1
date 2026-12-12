package ut.com.atlassian.puxinheihei;

import org.junit.Test;
import com.atlassian.puxinheihei.api.MyPluginComponent;
import com.atlassian.puxinheihei.impl.MyPluginComponentImpl;

import static org.junit.Assert.assertEquals;

public class MyComponentUnitTest {
    @Test
    public void testMyName() {
        MyPluginComponent component = new MyPluginComponentImpl(null);
        assertEquals("names do not match!", "myComponent", component.getName());
    }
}