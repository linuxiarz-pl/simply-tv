package android.graphics;

/** Stand-in for JVM unit tests: the DVB subtitle parser only needs non-null bitmaps. */
public final class Bitmap {
    public enum Config { ALPHA_8, RGB_565, ARGB_4444, ARGB_8888 }

    private final int width;
    private final int height;

    private Bitmap(int width, int height) {
        // the same contract as Android's
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("width and height must be > 0");
        this.width = width;
        this.height = height;
    }

    public static Bitmap createBitmap(int width, int height, Config config) {
        return new Bitmap(width, height);
    }

    public static Bitmap createBitmap(Bitmap source, int x, int y, int width, int height) {
        if (x < 0 || y < 0) throw new IllegalArgumentException("x and y must be >= 0");
        if (x + width > source.width) throw new IllegalArgumentException("x + width must be <= bitmap.width()");
        if (y + height > source.height) throw new IllegalArgumentException("y + height must be <= bitmap.height()");
        return new Bitmap(width, height);
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
}
