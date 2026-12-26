package ro.ecologic.leaf;

public final class ProtocolTest {
    private static int checks;
    private interface Action { void run(); }
    private static void equal(Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static void rejects(Action action) {
        checks++;
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Invalid input accepted");
    }
    public static void main(String[] args) {
        equal("483FDAA9CB4B", Protocol.deviceId(" 483fdaa9cb4b\n"));
        rejects(new Action() { public void run() { Protocol.deviceId("A9CB4B"); } });
        rejects(new Action() { public void run() { Protocol.deviceId("<html>redirect</html>"); } });
        equal(true, Protocol.hotspot("ecologic_A9CB4B"));
        equal(true, Protocol.hotspot("EcoLogic_kitchen_A9CB4B"));
        equal(false, Protocol.hotspot("Home"));
        equal("http://192.168.4.1", Protocol.localBase("192.168.4.1/"));
        equal("http://10.1.2.3:8080", Protocol.localBase("10.1.2.3:8080"));
        equal("http://172.31.0.1", Protocol.localBase("172.31.0.1"));
        rejects(new Action() { public void run() { Protocol.localBase("192.168.4.256"); } });
        rejects(new Action() { public void run() { Protocol.localBase("172.32.0.1"); } });
        rejects(new Action() { public void run() { Protocol.localBase("https://192.168.4.1"); } });
        rejects(new Action() { public void run() { Protocol.localBase("8.8.8.8"); } });
        rejects(new Action() { public void run() { Protocol.localBase("192.168.4.1/function"); } });
        rejects(new Action() { public void run() { Protocol.localBase("http://user:pass@192.168.4.1"); } });
        equal("https://ecologic.go.ro", Protocol.serverBase("https://ecologic.go.ro/"));
        rejects(new Action() { public void run() { Protocol.serverBase("http://ecologic.go.ro"); } });
        rejects(new Action() { public void run() { Protocol.serverBase("https://ecologic.go.ro/api"); } });
        rejects(new Action() { public void run() { Protocol.serverBase("https://user:pass@ecologic.go.ro"); } });
        equal("n=Home+%26+Garden&p=pass%2Bword%26%3D&mode=3", Protocol.wifiForm("Home & Garden", "pass+word&=", false));
        equal(true, Protocol.wifiForm("123456789012345678901234567890", "123456789012345678901234567890", false).contains("mode=3"));
        rejects(new Action() { public void run() { Protocol.wifiForm("", "password", false); } });
        rejects(new Action() { public void run() { Protocol.wifiForm("1234567890123456789012345678901", "password", false); } });
        rejects(new Action() { public void run() { Protocol.wifiForm("Home", "1234567", false); } });
        rejects(new Action() { public void run() { Protocol.wifiForm("Home", "1234567890123456789012345678901", false); } });
        rejects(new Action() { public void run() { Protocol.wifiForm("Home", "", true); } });
        rejects(new Action() { public void run() { Protocol.wifiForm("\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9", "password", false); } });
        equal("/function?data=%7B%22reboot%22%3A1%7D", Protocol.function("{\"reboot\":1}"));
        equal(1, Protocol.widgetType("toggle"));
        equal(2, Protocol.widgetType("simple-btn"));
        equal(3, Protocol.widgetType("3"));
        equal(0, Protocol.widgetType("unsupported"));
        equal("?data=%7B%22t%22%3A127%2C%22v%22%3A0%7D", Protocol.ajax(127, 0));
        equal("?data=%7B%22t%22%3A2%2C%22v%22%3A1024%7D", Protocol.ajax(2, 1024));
        rejects(new Action() { public void run() { Protocol.ajax(128, 1); } });
        rejects(new Action() { public void run() { Protocol.ajax(0, 1025); } });
        rejects(new Action() { public void run() { Protocol.ajax(-1, 0); } });
        System.out.println("PASS: " + checks + " protocol checks");
    }
}
