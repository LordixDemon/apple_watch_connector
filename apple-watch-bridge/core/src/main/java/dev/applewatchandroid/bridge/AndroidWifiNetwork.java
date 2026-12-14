package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** Bounded Android config selection. Diagnostic strings never include SSIDs or passwords. */
final class AndroidWifiNetwork {
    static final int MAX_CONFIG = 1024 * 1024;
    private final String ssid, password;
    private final WifiNetworkSyncCodec.SecurityMode security;
    private final boolean hidden;

    private AndroidWifiNetwork(
            String ssid,
            String password,
            WifiNetworkSyncCodec.SecurityMode security,
            boolean hidden) {
        this.ssid = ssid;
        this.password = password;
        this.security = security;
        this.hidden = hidden;
    }

    @Override public String toString() { return "AndroidWifiNetwork[credentials withheld]"; }
    WifiNetworkSyncCodec.SecurityMode security() { return security; }
    boolean hidden() { return hidden; }
    byte[] archive() { return WifiNetworkSyncCodec.add(ssid, password, security, hidden); }

    /**
     * Only the connected, Internet-validated WPA2-PSK, WPA2/WPA3 transition, or WPA3-SAE
     * (CCMP-only) network is shared, for either broadcast or hidden SSIDs.
     */
    static AndroidWifiNetwork select(byte[] xml, String status, String scan) {
        if (status == null || scan == null) fail();
        String current = currentSsid(status);
        String bssid = currentBssid(status);
        boolean statusWpa2 = status.contains("Security type: 2,");
        boolean statusSae = status.contains("Security type: 4,");
        if ((statusWpa2 == statusSae)
                || !status.contains("Supplicant state: COMPLETED")
                || !status.contains("&VALIDATED")
                || !status.contains("&INTERNET")) fail();
        WifiNetworkSyncCodec.SecurityMode scanMode = null;
        for (String line : scan.split("\n")) {
            if (line.stripLeading().startsWith(bssid + " ")) {
                scanMode = parseScanSecurity(line);
                break;
            }
        }
        if (scanMode == null || xml == null || xml.length == 0 || xml.length > MAX_CONFIG) fail();
        if (scanMode == WifiNetworkSyncCodec.SecurityMode.WPA2_PSK && !statusWpa2) fail();
        if (scanMode == WifiNetworkSyncCodec.SecurityMode.WPA3_SAE && !statusSae) fail();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // Android's Harmony factory lacks Xerces feature flags. Reject DTDs
            // before parsing; the platform parser cannot resolve an undeclared entity.
            rejectDeclarations(xml);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            // Suppress parser diagnostics, which can echo secret XML into stderr.
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
            var document = builder.parse(new ByteArrayInputStream(xml));
            var networks = document.getElementsByTagName("Network");
            AndroidWifiNetwork match = null;
            for (int i = 0; i < networks.getLength(); i++) {
                Element network = (Element) networks.item(i);
                var configs = network.getElementsByTagName("WifiConfiguration");
                if (configs.getLength() != 1) fail();
                Map<String, Element> values = new HashMap<>();
                for (var node = configs.item(0).getFirstChild(); node != null; node = node.getNextSibling()) {
                    if (node instanceof Element element && !element.getAttribute("name").isEmpty()) {
                        if (values.put(element.getAttribute("name"), element) != null) fail();
                    }
                }
                Element ssid = values.get("SSID");
                if (ssid == null || !ssid.getTagName().equals("string") || !quoted(ssid.getTextContent()).equals(current)) continue;
                if (match != null) fail();
                Element psk = values.get("PreSharedKey");
                Element hiddenEl = values.get("HiddenSSID");
                if (psk == null || !psk.getTagName().equals("string")
                        || hiddenEl == null || !hiddenEl.getTagName().equals("boolean")) fail();
                String hiddenValue = hiddenEl.getAttribute("value");
                if (!"false".equals(hiddenValue) && !"true".equals(hiddenValue)) fail();
                boolean isHidden = "true".equals(hiddenValue);

                ConfigSecurity configSecurity = parseConfigSecurity(network, values.get("AllowedKeyMgmt"));
                if (statusWpa2 && !configSecurity.psk) fail();
                if (statusSae && !configSecurity.sae) fail();
                if (scanMode == WifiNetworkSyncCodec.SecurityMode.WPA2_PSK && !configSecurity.psk) fail();
                if (scanMode == WifiNetworkSyncCodec.SecurityMode.WPA3_SAE && !configSecurity.sae) fail();

                match = new AndroidWifiNetwork(current, quoted(psk.getTextContent()), scanMode, isHidden);
            }
            if (match == null) fail();
            return match;
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Current Wi-Fi network cannot be shared");
        }
    }

    private record ConfigSecurity(boolean psk, boolean sae) { }

    private static ConfigSecurity parseConfigSecurity(Element network, Element allowedKeyMgmt) {
        boolean keyMgmtPsk = false;
        boolean keyMgmtSae = false;
        boolean keyMgmtEmpty = false;
        if (allowedKeyMgmt != null) {
            if (!allowedKeyMgmt.getTagName().equals("byte-array")) fail();
            String hex = allowedKeyMgmt.getTextContent().strip().toLowerCase(Locale.ROOT);
            switch (hex) {
                case "02" -> keyMgmtPsk = true;
                case "0001", "0100" -> keyMgmtSae = true;
                case "0201" -> { keyMgmtPsk = true; keyMgmtSae = true; }
                case "", "00" -> keyMgmtEmpty = true;
                default -> fail();
            }
        }

        boolean hasSecParams = false;
        boolean secParamsPsk = false;
        boolean secParamsSae = false;
        var paramLists = network.getElementsByTagName("SecurityParamsList");
        if (paramLists.getLength() > 1) fail();
        if (paramLists.getLength() == 1) {
            hasSecParams = true;
            Element list = (Element) paramLists.item(0);
            int paramCount = 0;
            for (var child = list.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (!(child instanceof Element param) || !"SecurityParams".equals(param.getTagName())) continue;
                paramCount++;
                Integer secType = null;
                Boolean isEnabled = null;
                for (var field = param.getFirstChild(); field != null; field = field.getNextSibling()) {
                    if (!(field instanceof Element el)) continue;
                    String name = el.getAttribute("name");
                    if ("SecurityType".equals(name)) {
                        if (!"int".equals(el.getTagName()) || secType != null) fail();
                        secType = Integer.parseInt(el.getAttribute("value"));
                    } else if ("IsEnabled".equals(name)) {
                        if (!"boolean".equals(el.getTagName()) || isEnabled != null) fail();
                        String enabledVal = el.getAttribute("value");
                        if (!"true".equals(enabledVal) && !"false".equals(enabledVal)) fail();
                        isEnabled = "true".equals(enabledVal);
                    }
                }
                if (secType == null) fail();
                if (Boolean.FALSE.equals(isEnabled)) continue;
                if (secType == 2) secParamsPsk = true;
                else if (secType == 4) secParamsSae = true;
                else fail();
            }
            if (paramCount == 0 || (!secParamsPsk && !secParamsSae)) fail();
        }

        if (!hasSecParams) {
            if (keyMgmtEmpty || (!keyMgmtPsk && !keyMgmtSae)) fail();
            return new ConfigSecurity(keyMgmtPsk, keyMgmtSae);
        }
        if (keyMgmtPsk && !secParamsPsk) fail();
        if (keyMgmtSae && !secParamsSae) fail();
        return new ConfigSecurity(secParamsPsk, secParamsSae);
    }

    private static WifiNetworkSyncCodec.SecurityMode parseScanSecurity(String line) {
        boolean hasPsk = false;
        boolean hasSae = false;
        int pos = 0;
        while (pos < line.length()) {
            int open = line.indexOf('[', pos);
            if (open < 0) break;
            int close = line.indexOf(']', open + 1);
            if (close < 0) break;
            String token = line.substring(open + 1, close);
            pos = close + 1;
            if (token.isEmpty() || token.indexOf(' ') >= 0) continue;
            if (token.contains("TKIP") || token.contains("EAP") || token.contains("WEP")
                    || token.contains("OWE") || token.startsWith("WPA-")) {
                return null;
            }
            if (token.startsWith("WPA2-") || token.startsWith("WPA3-") || token.startsWith("RSN-")) {
                int firstDash = token.indexOf('-');
                int ccmpIdx = token.indexOf("-CCMP", firstDash + 1);
                if (ccmpIdx < 0) return null;
                String cipher = token.substring(ccmpIdx + 1);
                if (!"CCMP".equals(cipher) && !"CCMP-128".equals(cipher)) return null;
                String akms = token.substring(firstDash + 1, ccmpIdx);
                if (akms.isEmpty()) return null;
                for (String akm : akms.split("\\+", -1)) {
                    if (Set.of("PSK", "PSK-SHA256", "FT/PSK").contains(akm)) {
                        hasPsk = true;
                    } else if (Set.of("SAE", "FT/SAE").contains(akm)) {
                        hasSae = true;
                    } else {
                        return null;
                    }
                }
            }
        }
        if (!hasPsk && !hasSae) return null;
        if (hasPsk && hasSae) return WifiNetworkSyncCodec.SecurityMode.WPA2_WPA3_TRANSITION;
        return hasSae ? WifiNetworkSyncCodec.SecurityMode.WPA3_SAE : WifiNetworkSyncCodec.SecurityMode.WPA2_PSK;
    }

    static String currentSsid(String status) {
        var matcher = Pattern.compile("(?m)^WifiInfo: SSID: \"([^\r\n]*)\", BSSID: ").matcher(status);
        if (!matcher.find()) { fail(); }
        return matcher.group(1);
    }

    static String currentBssid(String status) {
        var matcher = Pattern.compile("(?m)^WifiInfo: SSID: .*?, BSSID: ([0-9a-f:]{17}),").matcher(status);
        if (!matcher.find()) { fail(); }
        return matcher.group(1);
    }

    private static String quoted(String value) {
        if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            fail();
        }
        return value.substring(1, value.length() - 1);
    }

    private static void rejectDeclarations(byte[] xml) {
        for (byte value : xml) if (value == 0) fail(); // UTF-8 config only, no UTF-16 disguise.
        for (String declaration : new String[]{"<!DOCTYPE", "<!ENTITY"}) {
            byte[] needle = declaration.getBytes(StandardCharsets.US_ASCII);
            outer: for (int i = 0; i <= xml.length - needle.length; i++) {
                for (int j = 0; j < needle.length; j++) if (xml[i + j] != needle[j]) continue outer;
                fail();
            }
        }
    }

    private static void fail() { throw new IllegalArgumentException("Current Wi-Fi network cannot be shared"); }
}
