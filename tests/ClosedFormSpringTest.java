package io.github.c17hometoolkit;

import java.util.concurrent.atomic.AtomicBoolean;

public final class ClosedFormSpringTest {
    public static void main(String[] args) throws Exception {
        // 1. Initial conditions and analytic-vs-numeric derivative consistency across regimes.
        double[] allZetas = {0.0, 0.78, 0.84, 0.9998, 0.99995, 1.0, 1.00005, 1.07, 1.5, 2.8};
        for (double z : allZetas) {
            double k = 800.0;
            ClosedFormSpring s = ClosedFormSpring.create(123.4, -567.8, 400.0, k, z, 1.25);
            check(close(s.position(1.25), 123.4, 1e-9), "initial position exact for z=" + z);
            check(close(s.velocity(1.25), -567.8, 1e-9), "initial velocity exact for z=" + z);
            check(close(s.position(0.5), 123.4, 1e-9), "pre-start position clamps to initial for z=" + z);
            double[] dts = {0.01, 0.08, 0.21, 0.6};
            for (double dt : dts) {
                double eps = 2e-6;
                double t = s.startTimeSec() + dt;
                double anaV = s.velocity(t);
                double numV = (s.position(t + eps) - s.position(t - eps)) / (2 * eps);
                double tol = Math.max(1e-4, Math.abs(anaV) * 1e-5);
                check(close(anaV, numV, tol),
                        "analytic velocity matches numerical derivative z=" + z + " dt=" + dt
                                + " ana=" + anaV + " num=" + numV);
            }
        }

        // Critical band smoothness: zeta=1.0 vs zeta=0.99995 vs zeta=1.00005 share exact critical branch.
        ClosedFormSpring c1 = ClosedFormSpring.create(100.0, 0.0, 0.0, 600.0, 1.0, 0.0);
        ClosedFormSpring cLow = ClosedFormSpring.create(100.0, 0.0, 0.0, 600.0, 0.99995, 0.0);
        ClosedFormSpring cHigh = ClosedFormSpring.create(100.0, 0.0, 0.0, 600.0, 1.00005, 0.0);
        for (int i = 1; i <= 500; i++) {
            double t = i * 0.002;
            check(Math.abs(c1.position(t) - cLow.position(t)) < 1e-9, "lower band boundary exact match");
            check(Math.abs(c1.position(t) - cHigh.position(t)) < 1e-9, "upper band boundary exact match");
        }

        // 2. Energy monotonic non-increasing for any zeta and arbitrary initial velocities; dE/dt = -c*v^2.
        double[][] energyCases = {
            {245.0, 0.78, 120.0, 1500.0},
            {245.0, 0.84, -60.0, -900.0},
            {600.0, 1.0, 40.0, -800.0},
            {980.0, 1.07, -200.0, 2000.0},
            {300.0, 1.8, 75.0, -400.0},
            {246.0, 0.0, 100.0, -200.0}
        };
        for (double[] c : energyCases) {
            ClosedFormSpring s = ClosedFormSpring.create(c[2], c[3], 0.0, c[0], c[1]);
            double prevE = s.energy(0.0);
            for (int i = 1; i <= 2000; i++) {
                double t = i * 0.0015;
                double e = s.energy(t);
                check(e <= prevE + 1e-4, "energy must not increase k=" + c[0] + " z=" + c[1] + " t=" + t);
                prevE = e;
            }
            if (c[1] > 0.0) check(s.energy(20.0) < 1e-2, "energy converges toward zero for z=" + c[1]);
            double tMid = 0.137, eps = 1e-6;
            double numEdot = (s.energy(tMid + eps) - s.energy(tMid - eps)) / (2 * eps);
            double expectedEdot = -s.dampingCoefficient() * s.velocity(tMid) * s.velocity(tMid);
            check(close(numEdot, expectedEdot, Math.max(1e-2, Math.abs(expectedEdot) * 1e-6)),
                    "dE/dt equals -c*v^2 for z=" + c[1]);
        }

        // 3. Retarget C1 continuity and original instance immutability / thread safety.
        ClosedFormSpring s1 = ClosedFormSpring.create(300.0, 0.0, 1200.0, 980.0, 1.07, 0.0);
        double tInt = 0.065;
        double xBefore = s1.position(tInt), vBefore = s1.velocity(tInt);
        ClosedFormSpring s2 = s1.retarget(tInt, 0.0, 245.0, 0.78);
        check(close(s2.position(tInt), xBefore, 1e-9), "retarget position C0/C1 exact at tInt");
        check(close(s2.velocity(tInt), vBefore, 1e-9), "retarget velocity C1 exact at tInt");
        check(close(s2.startTimeSec(), tInt) && close(s2.target(), 0.0), "new spring clock origin and target updated");
        check(close(s1.target(), 1200.0) && close(s1.position(tInt), xBefore, 1e-9),
                "original immutable spring unaffected by retarget");
        // Cross-regime retarget: underdamped -> overdamped.
        ClosedFormSpring s3 = s2.retarget(0.19, 800.0, 1117.0, 1.07);
        check(close(s3.position(0.19), s2.position(0.19), 1e-9)
                && close(s3.velocity(0.19), s2.velocity(0.19), 1e-9),
                "underdamped->overdamped retarget C1 continuous");

        final ClosedFormSpring shared = ClosedFormSpring.create(50.0, 300.0, 1000.0, 1050.0, 1.07, 0.0);
        final AtomicBoolean failed = new AtomicBoolean(false);
        Thread[] threads = new Thread[8];
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                try {
                    for (int i = 0; i < 2000; i++) {
                        double ts = i * 0.0005;
                        ClosedFormSpring r = shared.retarget(0.05, -200.0, 245.0, 0.78);
                        if (Math.abs(r.position(0.05) - shared.position(0.05)) > 1e-9
                                || Double.isNaN(shared.velocity(ts))) failed.set(true);
                    }
                } catch (Throwable err) {
                    failed.set(true);
                }
            });
            threads[t].start();
        }
        for (Thread t : threads) t.join(5000L);
        check(!failed.get(), "concurrent retarget/evaluation on immutable spring is thread-safe");

        // 4. Overshoot physics:
        // 4a. Underdamped step overshoot equals exp(-pi*zeta/sqrt(1-zeta^2)) (zeta=0.78 ~ 1.99%, zeta=0.75 ~ 2.82%).
        for (double z : new double[]{0.75, 0.78, 0.82, 0.84}) {
            double k = 246.0;
            ClosedFormSpring s = ClosedFormSpring.create(100.0, 0.0, 0.0, k, z, 0.0);
            double minX = Double.MAX_VALUE;
            for (int i = 1; i <= 50000; i++) minX = Math.min(minX, s.position(i * 0.00002));
            double expectedMin = -100.0 * ClosedFormSpring.stepResponseOvershootRatio(z);
            check(close(minX, expectedMin, 0.03),
                    "step peak overshoot matches closed-form ratio z=" + z + " min=" + minX + " exp=" + expectedMin);
        }
        check(ClosedFormSpring.stepResponseOvershootRatio(0.78) * 100.0 > 1.8
                && ClosedFormSpring.stepResponseOvershootRatio(0.78) * 100.0 < 2.2, "zeta=0.78 overshoot ~1.99%");

        // 4b. Critical and overdamped 0% overshoot for v0=0 and bounded initial velocity envelope.
        for (double z : new double[]{1.0, 1.07, 1.5}) {
            for (double k : new double[]{600.0, 980.0, 1050.0, 1117.0}) {
                ClosedFormSpring rest = ClosedFormSpring.create(100.0, 0.0, 0.0, k, z, 0.0);
                double prevX = Double.MAX_VALUE;
                boolean monoApproach = true;
                for (int i = 1; i <= 4000; i++) {
                    double x = rest.position(i * 0.001);
                    if (x <= 0.0 || x > prevX + 1e-6) monoApproach = false;
                    prevX = x;
                }
                check(monoApproach, "0% overshoot monotonic approach from rest k=" + k + " z=" + z);

                // Bounded initial velocity toward target up to slow-pole boundary (overdamped) or critical B>=0.
                double w0 = Math.sqrt(k);
                double poleSlow = -w0 / (z + Math.sqrt(Math.max(0.0, z * z - 1.0)));
                double vBounded = Math.abs(z - 1.0) < 1e-4 ? -w0 * 100.0 : poleSlow * 100.0;
                ClosedFormSpring boundedV = ClosedFormSpring.create(100.0, vBounded, 0.0, k, z, 0.0);
                boolean noCross = true;
                for (int i = 1; i <= 5000; i++) {
                    if (boundedV.position(i * 0.001) < -1e-7) { noCross = false; break; }
                }
                check(noCross, "bounded initial velocity within physical bound also yields 0% overshoot k=" + k + " z=" + z);
            }
        }

        // 4c. Explicit documented physical boundary: excessive initial velocity TOWARD target legitimately
        // overshoots even at critical damping (x(t) = (1 - 15t)e^{-5t} for x0=1, v0=-20, w0=5 -> zero at t=1/15s).
        ClosedFormSpring extremeV = ClosedFormSpring.create(1.0, -20.0, 0.0, 25.0, 1.0, 0.0);
        check(Math.abs(extremeV.position(1.0 / 15.0)) < 1e-12 && extremeV.position(0.1) < 0.0,
                "physical boundary case: large v0 toward target crosses at t=1/15s (spring must not fake-clamp physics)");

        // 5. k/r conversion and argument validation.
        double period = 0.194;
        double kFromR = ClosedFormSpring.kFromPeriod(period);
        check(close(kFromR, (2.0 * Math.PI / period) * (2.0 * Math.PI / period), 1e-9), "k=(2pi/r)^2 formula");
        check(close(2.0 * Math.PI / Math.sqrt(kFromR), period, 1e-12), "period roundtrip r=2pi/sqrt(k)");
        expectIllegalArg(() -> ClosedFormSpring.create(0, 0, 1, 0, 1.0, 0), "k=0 rejected");
        expectIllegalArg(() -> ClosedFormSpring.create(0, 0, 1, -10, 1.0, 0), "negative k rejected");
        expectIllegalArg(() -> ClosedFormSpring.create(0, 0, 1, Double.NaN, 1.0, 0), "NaN k rejected");
        expectIllegalArg(() -> ClosedFormSpring.create(0, 0, 1, Double.POSITIVE_INFINITY, 1.0, 0), "Inf k rejected");
        expectIllegalArg(() -> ClosedFormSpring.create(0, 0, 1, 100, -0.01, 0), "negative zeta rejected");
        expectIllegalArg(() -> ClosedFormSpring.create(Double.NaN, 0, 1, 100, 1.0, 0), "NaN position rejected");
        expectIllegalArg(() -> ClosedFormSpring.kFromPeriod(0.0), "zero period rejected");
        expectIllegalArg(() -> ClosedFormSpring.stepResponseOvershootRatio(-0.1), "negative overshoot zeta rejected");
        expectIllegalArg(() -> s1.settleTimeMs(0.0), "zero tolerance invalid");

        System.out.println("ClosedFormSpringTest passed");
    }

    private static void expectIllegalArg(Runnable r, String label) {
        boolean threw = false;
        try { r.run(); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "expected IllegalArgumentException for " + label);
    }

    private static boolean close(double a, double b, double tol) {
        return Math.abs(a - b) <= tol;
    }

    private static boolean close(double a, double b) {
        return Math.abs(a - b) <= 1e-6;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
