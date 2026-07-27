package ir.classnotebot;

import org.json.JSONArray;

/**
 * A live Adobe Connect room cannot be opened before the professor starts it.
 * Clicking ورود به کلاس succeeds, but the room then sits on a waiting screen
 * ("Waiting for Host / The meeting has not yet started") and no audio exists
 * yet. So the runner has to sit in that room and watch it, instead of assuming
 * the class began the moment the button was clicked.
 */
public class RoomWatch {

    /**
     * Reports whether the room is still waiting for the host.
     *
     * @param waitTexts phrases that identify the waiting screen.
     */
    public static String probeRoom(JSONArray waitTexts) {
        return Automation.HELPERS +
                "(function(){\n" +
                "  var want = " + waitTexts.toString() + ";\n" +
                "  var body = document.body ? (document.body.innerText||'') : '';\n" +
                "  var t = window.__cnb.norm(body);\n" +
                "  var waiting = false, hit = '';\n" +
                "  for(var i=0;i<want.length;i++){\n" +
                "    var w = window.__cnb.norm(want[i]);\n" +
                "    if(w && t.indexOf(w)>=0){ waiting = true; hit = want[i]; break; }\n" +
                "  }\n" +
                "  var media = document.querySelectorAll('video,audio');\n" +
                "  var playing = 0;\n" +
                "  for(var j=0;j<media.length;j++){\n" +
                "    var m = media[j];\n" +
                "    if(!m.paused && m.currentTime > 0) playing++;\n" +
                "  }\n" +
                "  return JSON.stringify({waiting:waiting, hit:hit,\n" +
                "    media:media.length, playing:playing,\n" +
                "    canvas:document.querySelectorAll('canvas').length,\n" +
                "    len:t.length});\n" +
                "})();";
    }
}
