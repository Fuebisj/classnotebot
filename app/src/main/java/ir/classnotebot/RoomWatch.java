package ir.classnotebot;

import org.json.JSONArray;

/**
 * A live Adobe Connect room cannot be opened before the professor starts it.
 * Clicking ورود به کلاس succeeds, but the room then sits on a waiting screen
 * ("Waiting for Host / The meeting has not yet started") and no audio exists
 * yet. So the runner has to sit in that room and watch it, instead of assuming
 * the class began the moment the button was clicked.
 *
 * Deciding "the class has started" from the absence of the waiting text was not
 * enough in practice. A class ran with seventeen people in it, the host was
 * speaking, and the app still reported that nothing had begun, because:
 *
 *  - The real room is drawn inside nested frames, so the top document holds
 *    almost no text, no canvas and no media element. That looked like a blank
 *    page, and a blank page was being treated as "still waiting".
 *  - Audio in the HTML client arrives over WebRTC, so there is frequently no
 *    playing <audio> element to find even while the professor is talking.
 *
 * The reliable signal is the room's own furniture: the attendee list, the host
 * list, the chat box, and the "Nothing is being shared" placeholder only exist
 * once you are actually inside a started meeting. So this probe walks every
 * reachable frame and looks for those positive markers, and they outrank the
 * waiting text if both happen to be present.
 */
public class RoomWatch {

    /**
     * Describes what the room currently looks like.
     *
     * @param waitTexts phrases that identify the waiting screen.
     * @param roomTexts phrases that only exist inside a started meeting.
     */
    public static String probeRoom(JSONArray waitTexts, JSONArray roomTexts) {
        return Automation.HELPERS +
                "(function(){\n" +
                "  var want = " + waitTexts.toString() + ";\n" +
                "  var room = " + roomTexts.toString() + ";\n" +
                "  var acc = {text:'', canvas:0, media:0, playing:0,\n" +
                "             frames:0, blocked:0, docs:0};\n" +
                "  function scan(doc, depth){\n" +
                "    try{\n" +
                "      acc.docs++;\n" +
                "      acc.text += ' ' + (doc.body ? (doc.body.innerText||'') : '');\n" +
                "      acc.canvas += doc.querySelectorAll('canvas').length;\n" +
                "      var m = doc.querySelectorAll('video,audio');\n" +
                "      acc.media += m.length;\n" +
                "      for(var j=0;j<m.length;j++){\n" +
                "        if(!m[j].paused && m[j].currentTime > 0) acc.playing++;\n" +
                "      }\n" +
                "    }catch(e){}\n" +
                "    if(depth >= 4) return;\n" +
                "    var fr;\n" +
                "    try{ fr = doc.querySelectorAll('iframe,frame'); }catch(e){ return; }\n" +
                "    for(var i=0;i<fr.length;i++){\n" +
                "      acc.frames++;\n" +
                "      try{\n" +
                "        var d = fr[i].contentDocument;\n" +
                "        if(d) scan(d, depth+1); else acc.blocked++;\n" +
                "      }catch(e){ acc.blocked++; }\n" +
                "    }\n" +
                "  }\n" +
                "  scan(document, 0);\n" +
                "  var t = window.__cnb.norm(acc.text);\n" +
                "  var waiting = false, hit = '';\n" +
                "  for(var i=0;i<want.length;i++){\n" +
                "    var w = window.__cnb.norm(want[i]);\n" +
                "    if(w && t.indexOf(w)>=0){ waiting = true; hit = want[i]; break; }\n" +
                "  }\n" +
                "  var inRoom = false, mark = '';\n" +
                "  for(var k=0;k<room.length;k++){\n" +
                "    var s = window.__cnb.norm(room[k]);\n" +
                "    if(s && t.indexOf(s)>=0){ inRoom = true; mark = room[k]; break; }\n" +
                "  }\n" +
                "  return JSON.stringify({waiting:waiting, hit:hit,\n" +
                "    inRoom:inRoom, mark:mark,\n" +
                "    media:acc.media, playing:acc.playing, canvas:acc.canvas,\n" +
                "    frames:acc.frames, blocked:acc.blocked, docs:acc.docs,\n" +
                "    len:t.length});\n" +
                "})();";
    }
}
