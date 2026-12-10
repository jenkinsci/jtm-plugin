package io.jenkins.plugins.jtm.ui.facility3d;

import hudson.Extension;
import jenkins.model.GlobalConfiguration;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * Manage Jenkins → System → "JTM – experimental features". Everything here is
 * off by default; an experimental page answers 404 while its switch is off.
 */
@Extension
public class JtmExperimentalConfiguration extends GlobalConfiguration {

    /** 3D test facility at {@code /jtm/3d/} and {@code /jtm/runs/{id}/3d/}. */
    private boolean facility3d;

    public JtmExperimentalConfiguration() {
        load();
    }

    public static JtmExperimentalConfiguration get() {
        return GlobalConfiguration.all().get(JtmExperimentalConfiguration.class);
    }

    public boolean isFacility3d() {
        return facility3d;
    }

    @DataBoundSetter
    public void setFacility3d(boolean facility3d) {
        this.facility3d = facility3d;
        save();
    }
}
