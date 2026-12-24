package core;

public class Machine {
    private final Settings settings;

    public Machine(Settings settings) { this.settings = settings; }

    public String describe() { return "Java with " + settings.getBits() + " bits"; }
}
