package com.example.streamertp;

/** One row of the TP MACRO window. Saved fields are written to config/streamertp.json. */
public class TpMacro {
    public String name = "Macro";
    /** "/tpahere Name" is sent as a command; anything without a leading slash is sent as chat. */
    public String command = "";
    public double seconds = 3.0;
    /** GLFW key code or mouse button number, -1 = none. */
    public int keyCode = -1;
    public boolean keyIsMouse = false;

    // runtime only, never saved (macros always start switched off)
    public transient boolean enabled = false;
    public transient long nextSendAt = 0;
    public transient boolean keyWasDown = false;
}
