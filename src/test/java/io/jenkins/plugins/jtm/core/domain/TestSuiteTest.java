package io.jenkins.plugins.jtm.core.domain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestSuiteTest {

    @Test
    public void constructor_requiresIdAndName() {
        assertThatThrownBy(() -> new TestSuite(null, "n", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new TestSuite("id", null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void isRoot_dependsOnParent() {
        assertThat(new TestSuite("S-1", "Root", null).isRoot()).isTrue();
        assertThat(new TestSuite("S-2", "Child", "S-1").isRoot()).isFalse();
    }

    @Test
    public void addTestCase_ignoresDuplicates() {
        TestSuite s = new TestSuite("S-1", "Root", null);
        s.addTestCase("TC-1");
        s.addTestCase("TC-1");
        s.addTestCase("TC-2");
        assertThat(s.getTestCaseIds()).containsExactly("TC-1", "TC-2");
        assertThat(s.getTotalCount()).isEqualTo(2);

        s.removeTestCase("TC-1");
        s.removeTestCase("unknown");
        assertThat(s.getTestCaseIds()).containsExactly("TC-2");
    }

    @Test
    public void addChildSuite_ignoresDuplicates() {
        TestSuite s = new TestSuite("S-1", "Root", null);
        s.addChildSuite("S-2");
        s.addChildSuite("S-2");
        assertThat(s.getChildSuiteIds()).containsExactly("S-2");
    }

    @Test
    public void lists_areUnmodifiableAndSettersCopy() {
        TestSuite s = new TestSuite("S-1", "Root", null);
        List<String> tags = new ArrayList<>(List.of("a"));
        s.setTags(tags);
        tags.add("b");
        assertThat(s.getTags()).containsExactly("a");
        assertThatThrownBy(() -> s.getTags().add("c")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> s.getTestCaseIds().add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> s.getChildSuiteIds().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }
}
