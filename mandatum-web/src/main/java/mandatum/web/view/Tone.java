package mandatum.web.view;

import java.util.Locale;

// The color of a message
public enum Tone {
    // What was asked is done
    INFO,
    // Something traded
    OK,
    // Something was canceled without asking for it
    WARNING,
    // What was asked is not done
    ERROR;

    public String css() {
        return "toast-" + name().toLowerCase(Locale.ROOT);
    }
}
