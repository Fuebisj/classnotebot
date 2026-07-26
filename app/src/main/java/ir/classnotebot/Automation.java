package ir.classnotebot;

import org.json.JSONArray;

/**
 * Builds the JavaScript that is injected into the WebView to find and click
 * elements by visible text.
 *
 * The normalisation rules mirror TextNormalizer.java exactly:
 *   - remove ZWNJ (\u200c) and RTL/LTR direction marks
 *   - Arabic Yeh/Kaf -> Persian Yeh/Keheh
 *   - Arabic-Indic digits -> ASCII digits
 *   - collapse whitespace, lowercase
 *
 * Every probe returns a JSON string so the Java side can log exactly which
 * candidate texts were present on the page when a match failed. That is what
 * turns a silent failure into a fixable one.
 */
public class Automation {

    /** JS helpers injected once per page. */
    public static final String HELPERS =
            "window.__cnb = window.__cnb || {};\n" +
            "window.__cnb.norm = function(s){\n" +
            "  if(!s) return '';\n" +
            "  s = String(s);\n" +
            "  s = s.replace(/[\\u200c\\u200d\\u200e\\u200f\\u202a-\\u202e\\ufeff]/g,'');\n" +
            "  s = s.replace(/[\\u064a\\u0649]/g,'\\u06cc');\n" +
            "  s = s.replace(/\\u0643/g,'\\u06a9');\n" +
            "  s = s.replace(/\\u06c0/g,'\\u0647');\n" +
            "  s = s.replace(/[\\u0660-\\u0669]/g,function(c){return String.fromCharCode(c.charCodeAt(0)-0x0660+48);});\n" +
            "  s = s.replace(/[\\u06f0-\\u06f9]/g,function(c){return String.fromCharCode(c.charCodeAt(0)-0x06f0+48);});\n" +
            "  s = s.replace(/\\s+/g,' ').trim().toLowerCase();\n" +
            "  return s;\n" +
            "};\n" +
            "window.__cnb.visible = function(el){\n" +
            "  var r = el.getBoundingClientRect();\n" +
            "  if(r.width<=0 || r.height<=0) return false;\n" +
            "  var st = window.getComputedStyle(el);\n" +
            "  return st.visibility!=='hidden' && st.display!=='none' && st.opacity!=='0';\n" +
            "};\n" +
            "window.__cnb.label = function(el){\n" +
            "  return (el.innerText || el.textContent || el.value || \n" +
            "          el.getAttribute('aria-label') || el.getAttribute('title') || '');\n" +
            "};\n" +
            "window.__cnb.candidates = function(sel){\n" +
            "  var out = [];\n" +
            "  var nodes = document.querySelectorAll(sel);\n" +
            "  for(var i=0;i<nodes.length;i++){\n" +
            "    var el = nodes[i];\n" +
            "    if(!window.__cnb.visible(el)) continue;\n" +
            "    out.push(el);\n" +
            "  }\n" +
            "  return out;\n" +
            "};\n";

    /**
     * Clicks the first visible element whose label contains any of the given
     * texts, while never clicking anything matching forbiddenTexts
     * (attendance links must never be touched).
     *
     * Returns JSON: {"ok":bool,"clicked":"...","seen":[...first 40 labels...]}
     */
    public static String clickByText(JSONArray clickableSelectors,
                                     JSONArray wantedTexts,
                                     JSONArray forbiddenTexts) {
        String sel = joinSelectors(clickableSelectors);
        return HELPERS +
                "(function(){\n" +
                "  var want = " + wantedTexts.toString() + ".map(window.__cnb.norm);\n" +
                "  var bad  = " + forbiddenTexts.toString() + ".map(window.__cnb.norm);\n" +
                "  var els = window.__cnb.candidates(" + quote(sel) + ");\n" +
                "  var seen = [];\n" +
                "  for(var i=0;i<els.length;i++){\n" +
                "    var raw = window.__cnb.label(els[i]);\n" +
                "    var t = window.__cnb.norm(raw);\n" +
                "    if(t && seen.length<40) seen.push(t.substring(0,60));\n" +
                "    if(!t) continue;\n" +
                "    var isBad = false;\n" +
                "    for(var b=0;b<bad.length;b++){ if(bad[b] && t.indexOf(bad[b])>=0){ isBad=true; break; } }\n" +
                "    if(isBad) continue;\n" +
                "    for(var w=0;w<want.length;w++){\n" +
                "      if(want[w] && t.indexOf(want[w])>=0){\n" +
                "        els[i].scrollIntoView({block:'center'});\n" +
                "        els[i].click();\n" +
                "        return JSON.stringify({ok:true, clicked:t.substring(0,80), seen:seen});\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "  return JSON.stringify({ok:false, clicked:null, seen:seen});\n" +
                "})();";
    }

    /**
     * Detects whether the current page is really a logged-in LMS page or a
     * login form. Used to avoid starting a recording against a login screen.
     */
    public static String probeSession() {
        return HELPERS +
                "(function(){\n" +
                "  var hasPassword = document.querySelectorAll(\"input[type='password']\").length>0;\n" +
                "  var host = location.host;\n" +
                "  var bodyLen = (document.body ? document.body.innerText.length : 0);\n" +
                "  return JSON.stringify({host:host, path:location.pathname,\n" +
                "    loginForm:hasPassword, textLength:bodyLen, title:document.title});\n" +
                "})();";
    }

    /**
     * Reports every media element and its playback state. This is how we learn
     * whether the Adobe Connect archive actually produces audio inside a
     * WebView, and whether the stream is a plain <video>/<audio> element
     * (which could be downloaded directly instead of re-recorded).
     */
    public static String probeMedia() {
        return HELPERS +
                "(function(){\n" +
                "  var out = [];\n" +
                "  var m = document.querySelectorAll('video,audio');\n" +
                "  for(var i=0;i<m.length;i++){\n" +
                "    out.push({tag:m[i].tagName, src:(m[i].currentSrc||m[i].src||'').substring(0,300),\n" +
                "      paused:m[i].paused, muted:m[i].muted, volume:m[i].volume,\n" +
                "      duration:m[i].duration, time:m[i].currentTime, ready:m[i].readyState});\n" +
                "  }\n" +
                "  var frames = [];\n" +
                "  var f = document.querySelectorAll('iframe');\n" +
                "  for(var j=0;j<f.length;j++){ frames.push((f[j].src||'').substring(0,200)); }\n" +
                "  return JSON.stringify({media:out, iframes:frames, url:location.href.split('?')[0]});\n" +
                "})();";
    }

    /** Forces every media element to play unmuted at full volume. */
    public static String forcePlay() {
        return HELPERS +
                "(function(){\n" +
                "  var m = document.querySelectorAll('video,audio');\n" +
                "  var n = 0;\n" +
                "  for(var i=0;i<m.length;i++){\n" +
                "    try { m[i].muted = false; m[i].volume = 1.0; var p = m[i].play(); n++; } catch(e){}\n" +
                "  }\n" +
                "  return JSON.stringify({played:n});\n" +
                "})();";
    }

    private static String joinSelectors(JSONArray arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (sb.length() > 0) sb.append(",");
            sb.append(arr.optString(i));
        }
        if (sb.length() == 0) sb.append("a,button");
        return sb.toString();
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
