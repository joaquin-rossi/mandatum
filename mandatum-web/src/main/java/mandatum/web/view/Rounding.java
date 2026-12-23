package mandatum.web.view;

// Round values for the axes of the charts
final class Rounding {
    private Rounding() {}

    // The first of 1, 2, 5, 10, 20, 50... that is not less
    static double step(double atLeast) {
        return first(atLeast, 1, 2, 5);
    }

    // Closer to the value, for the end of an axis
    static double up(double atLeast) {
        return first(atLeast, 1, 1.5, 2, 3, 4, 5, 6, 8);
    }

    private static double first(double atLeast, double... factors) {
        for (double power = 1; ; power *= 10) {
            for (double factor : factors) {
                double value = factor * power;
                if (value >= atLeast && value == Math.rint(value)) return value;
            }
        }
    }
}
