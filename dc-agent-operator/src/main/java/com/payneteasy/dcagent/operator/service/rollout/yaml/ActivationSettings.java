package com.payneteasy.dcagent.operator.service.rollout.yaml;

import java.time.Duration;

/** {@code activate} and {@code verify} of one level (step, task, defaults); {@code null} — not set there. */
public record ActivationSettings(ActivateType activate, Duration timeout, Duration stable) {

    public static final ActivationSettings EMPTY = new ActivationSettings(null, null, null);

    /** This level over a more general one; {@code verify} is merged key by key. */
    public ActivationSettings over(ActivationSettings aGeneral) {
        return new ActivationSettings(
                  activate != null ? activate : aGeneral.activate
                , timeout  != null ? timeout  : aGeneral.timeout
                , stable   != null ? stable   : aGeneral.stable
        );
    }

    public boolean isEmpty() {
        return equals(EMPTY);
    }
}
