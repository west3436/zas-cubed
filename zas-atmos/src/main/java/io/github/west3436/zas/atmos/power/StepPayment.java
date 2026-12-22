package io.github.west3436.zas.atmos.power;

import io.github.west3436.ss13.api.power.DevicePower;

/**
 * Has each payment for a device buy one atmos tick of its work. A provider pays for one step at a time
 * ({@link DevicePower#drawPerStep}), but the lease it gives lasts two ({@link
 * DevicePower#LEASE_TICKS}), so that a device and its provider needn't step in any order. A device
 * that worked for as long as its lease lasts would do two steps' work on one payment.
 *
 * <p>So a device whose work has an amount, such as a pump or a recharger, runs while it is {@linkplain
 * #powered() powered}, and works only in a step that is {@linkplain #spend() paid for}. On full power
 * that is every step. On less, it works as often as it is paid for, and stays on in between.
 *
 * <p>Server thread only.
 */
public final class StepPayment {
    private final DevicePower power;

    /** Whether the last step found a payment made since the step before it. */
    private boolean sawPayment;

    /**
     * @param power the device's power
     */
    public StepPayment(DevicePower power) {
        this.power = power;
    }

    /**
     * Whether the device, while it is on, has power to run on: paid for, or any power at all when it is
     * set to draw nothing. The lease it holds while off, at no cost, doesn't run it.
     */
    public boolean powered() {
        return power.paidFor() || (power.draw() == 0 && power.isPowered());
    }

    /**
     * Whether a payment covers this step's work, using it up. Call it once each step, whether or not the
     * device is on.
     *
     * <p>A payment made since the last step is this step's. An older one that the lease still runs on was
     * the last step's, unless that step didn't see it: a device that steps just before its provider, in
     * the same game tick, is always one payment behind.
     */
    public boolean spend() {
        boolean fresh = power.suppliedThisStep();
        boolean paid = powered() && (fresh || !sawPayment || power.testPowered() || power.draw() == 0);
        sawPayment = fresh;
        return paid;
    }
}
