package io.github.west3436.zas.atmos.power;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.ss13.api.power.DevicePower;
import io.github.west3436.ss13.api.power.PowerChannel;
import io.github.west3436.ss13.api.power.PowerPriority;
import io.github.west3436.ss13.api.power.PowerProvider;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;

/**
 * Each payment for a device buys one atmos tick of work, whichever of the device and its provider steps
 * first. The device and the provider each step once every {@link DevicePower#PERIOD} game ticks, at every
 * pair of places in the period, and in both orders where they share a game tick.
 */
class StepPaymentTest {
    private static final PowerProvider PROVIDER = new PowerProvider() {
        @Override
        public int precedence() {
            return BACKUP;
        }

        @Override
        public boolean providing() {
            return true;
        }
    };

    private long now;
    private int draw = 20;
    private final DevicePower power =
            new DevicePower(PowerChannel.EQUIPMENT, PowerPriority.NORMAL, () -> draw, () -> now);
    private final StepPayment payment = new StepPayment(power);

    /** What a run came to: payments made, steps worked, and steps the device had no power in. */
    private record Run(int payments, int worked, int unpowered) {}

    /**
     * Runs periods of a device and its provider from now.
     *
     * @param deviceAt the device's game tick in the period
     * @param providerAt the provider's
     * @param deviceFirst which steps first if they are the same
     * @param pays whether the provider pays in a period, by its number
     */
    private Run run(int periods, int deviceAt, int providerAt, boolean deviceFirst, IntPredicate pays) {
        int payments = 0;
        int worked = 0;
        int unpowered = 0;
        long start = now;
        for (; now < start + (long) periods * DevicePower.PERIOD; now++) {
            int at = (int) ((now - start) % DevicePower.PERIOD);
            int period = (int) ((now - start) / DevicePower.PERIOD);
            for (boolean device : new boolean[] {deviceFirst, !deviceFirst}) {
                if (device && at == deviceAt) {
                    worked += payment.spend() ? 1 : 0;
                    unpowered += payment.powered() ? 0 : 1;
                } else if (!device && at == providerAt && pays.test(period)) {
                    assertTrue(power.supply(PROVIDER));
                    payments++;
                }
            }
        }
        return new Run(payments, worked, unpowered);
    }

    private interface Order {
        void check(int deviceAt, int providerAt, boolean deviceFirst);
    }

    /** Every place in the period for each, a quarter of a period apart, with both orders in one game tick. */
    private static void everyOrder(Order order) {
        for (int d = 0; d < DevicePower.PERIOD; d += 5) {
            for (int p = 0; p < DevicePower.PERIOD; p += 5) {
                order.check(d, p, true);
                order.check(d, p, false);
            }
        }
    }

    /** On full power a device works in every step from its first payment on, in any order. */
    @Test
    void full_power_works_every_step() {
        everyOrder((d, p, first) -> {
            StepPaymentTest t = new StepPaymentTest();
            t.run(2, d, p, first, i -> true); // the first payment may come after the first step
            assertEquals(new Run(10, 10, 0), t.run(10, d, p, first, i -> true), d + ", " + p + ", " + first);
        });
    }

    /** One payment is one step's work, though its lease lasts two. */
    @Test
    void one_payment_works_one_step() {
        everyOrder((d, p, first) -> assertEquals(
                1, new StepPaymentTest().run(10, d, p, first, i -> i == 3).worked(), d + ", " + p + ", " + first));
    }

    /**
     * Paid for every other step, a device works half of them, and keeps its power in between. Only one
     * that steps just before its provider, in the same game tick, sees the lease end as it is renewed.
     */
    @Test
    void half_power_works_half_the_steps_and_stays_on() {
        everyOrder((d, p, first) -> {
            StepPaymentTest t = new StepPaymentTest();
            t.run(2, d, p, first, i -> i % 2 == 0);
            int unpowered = d == p && first ? 10 : 0;
            assertEquals(
                    new Run(10, 10, unpowered), t.run(20, d, p, first, i -> i % 2 == 0), d + ", " + p + ", " + first);
        });
    }

    /** After a power cut the first payment is worked again, one step for one payment. */
    @Test
    void a_cut_leaves_nothing_owed_or_left_over() {
        everyOrder((d, p, first) -> {
            StepPaymentTest t = new StepPaymentTest();
            Run run = t.run(30, d, p, first, i -> i < 5 || (i >= 15 && i < 20));
            assertEquals(new Run(10, 10, run.unpowered()), run, d + ", " + p + ", " + first);
        });
    }

    /** A lease taken at no cost, while the device was off, buys no work; the first payment after does. */
    @Test
    void a_free_lease_works_nothing() {
        draw = 0;
        power.supply(PROVIDER);
        payment.spend();
        draw = 20;
        now += DevicePower.PERIOD;
        assertFalse(payment.powered(), "powered by a lease that cost nothing");
        assertFalse(payment.spend(), "worked on a lease that cost nothing");
        now += DevicePower.PERIOD;
        power.supply(PROVIDER);
        assertTrue(payment.spend(), "didn't work on its first payment");
    }

    /** Set to draw nothing, or test-powered, it works in every step it has power. */
    @Test
    void with_nothing_to_pay_it_works_while_powered() {
        draw = 0;
        assertFalse(payment.spend(), "worked with no provider");
        power.supply(PROVIDER);
        assertTrue(payment.spend(), "the first step of a free lease");
        now += DevicePower.PERIOD;
        assertTrue(payment.spend(), "the second step of a free lease");
        now += DevicePower.PERIOD;
        assertFalse(payment.spend(), "worked past its lease");
        draw = 20;
        power.setTestPowered(true);
        for (int i = 0; i < 3; i++) {
            assertTrue(payment.spend(), "test power, step " + i);
            now += DevicePower.PERIOD;
        }
    }
}
