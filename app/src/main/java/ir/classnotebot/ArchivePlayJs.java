package ir.classnotebot;

/**
 * An archive session does not start playing on its own.
 *
 * Opening a row from جلسات برگزار شده lands on a player that is paused behind a
 * "Play Recording" overlay, and the whole player lives inside a frame. Nothing
 * comes out of the speakers until that overlay is pressed, so a recording
 * started at that moment captures pure silence and is thrown away by the
 * no-audio check.
 *
 * Three things the real player taught this file:
 *
 *  1. Scripted events are refused. element.click(), and even a full
 *     pointerdown/mousedown/mouseup/click sequence, leave the overlay exactly
 *     where it was, and the player has no keyboard shortcut either. Only a
 *     genuine press starts the session, so this script's real job is to say
 *     *where* to press: AutoRunner sends the touch.
 *  2. The player never exposes a video or audio element. It draws itself onto a
 *     canvas and its sound arrives over the network, so "is it playing?" can
 *     never be answered by inspecting media elements, and forcePlay reports
 *     nothing to play. The one honest signal is the overlay itself: while it is
 *     on screen the session is paused, and the moment it vanishes the session
 *     is running. That is why dlg is reported.
 *  3. Matching text loosely is dangerous. The word "play" hides inside the
 *     class name chatTabDisplayName, which made the chat tab look like a play
 *     button and pulled touches into the wrong corner of the room. "play" is
 *     only accepted as a word of its own now.
 *
 * Pressing play twice would pause the session again, so the caller asks for a
 * scripted press on the first attempt only and merely looks on the others.
 */
public class ArchivePlayJs {

    /**
     * Starts, or just inspects, the archive player.
     *
     * @param click true to also attempt a scripted press, false to only look.
     * @return JSON: {media,playing,cur,dur,clicked,canvas,frames,dlg,bx,by,bs,pw,ph,best}
     *         dlg is true while the Play Recording overlay is still on screen,
     *         and is the only dependable state this player gives away.
     *         bx and by are the centre of the best candidate in CSS pixels of
     *         the top document; bs says how much that candidate is trusted
     *         (5 and above is a real play control, below that is a guess); and
     *         pw/ph give the viewport those coordinates belong to, so the
     *         caller can scale the point onto the WebView. bx is -1 when
     *         nothing at all was found.
     *         cur and dur are whole seconds, and are normally 0 here.
     */
    public static String startPlayback(boolean click) {
        return "(function(){\n" +
        "  var doClick = " + (click ? "true" : "false") + ";\n" +
        "  var out={media:0,playing:false,cur:0,dur:0,clicked:null,canvas:0,frames:0,\n" +
        "    dlg:false,bx:-1,by:-1,bs:0,pw:0,ph:0,best:null};\n" +
        "  try{ out.pw=Math.floor(window.innerWidth); out.ph=Math.floor(window.innerHeight); }catch(e){}\n" +
        "  // 'play' must stand on its own: chatTabDisplayName is not a button.\n" +
        "  var strong=/play\\s*recording/i;\n" +
        "  var weak=/(^|[^a-z])(play|resume)([^a-z]|$)|\\u067e\\u062e\\u0634/i;\n" +
        "  var bestScore=-1;\n" +
        "  function offer(score,x,y,what){\n" +
        "    if(score>bestScore){ bestScore=score; out.bs=score;\n" +
        "      out.bx=Math.floor(x); out.by=Math.floor(y);\n" +
        "      out.best=String(what).replace(/\\s+/g,' ').substring(0,60); }\n" +
        "  }\n" +
        "  function fire(el,doc,x,y){\n" +
        "    var win=doc.defaultView||window;\n" +
        "    var seq=['pointerover','pointerdown','mousedown','pointerup','mouseup','click'];\n" +
        "    for(var i=0;i<seq.length;i++){\n" +
        "      var n=seq[i];\n" +
        "      try{\n" +
        "        var ev=null;\n" +
        "        if(n.indexOf('pointer')===0){\n" +
        "          if(!win.PointerEvent) continue;\n" +
        "          ev=new win.PointerEvent(n,{bubbles:true,cancelable:true,view:win,\n" +
        "            clientX:x,clientY:y,button:0,buttons:(n==='pointerdown'?1:0),\n" +
        "            pointerType:'mouse',isPrimary:true});\n" +
        "        } else {\n" +
        "          ev=new win.MouseEvent(n,{bubbles:true,cancelable:true,view:win,\n" +
        "            clientX:x,clientY:y,button:0});\n" +
        "        }\n" +
        "        el.dispatchEvent(ev);\n" +
        "      }catch(e){}\n" +
        "    }\n" +
        "    try{ if(el.click) el.click(); }catch(e){}\n" +
        "  }\n" +
        "  function scan(doc,depth,ox,oy){\n" +
        "    if(!doc||depth>4) return;\n" +
        "    try{\n" +
        "      var m=doc.querySelectorAll('video,audio');\n" +
        "      for(var i=0;i<m.length;i++){\n" +
        "        out.media++;\n" +
        "        try{ m[i].muted=false; m[i].volume=1.0; if(doClick) m[i].play(); }catch(e){}\n" +
        "        try{ if(m[i].currentTime>out.cur) out.cur=Math.floor(m[i].currentTime); }catch(e){}\n" +
        "        try{ if(isFinite(m[i].duration)&&m[i].duration>out.dur) out.dur=Math.floor(m[i].duration); }catch(e){}\n" +
        "        try{ if(!m[i].paused&&m[i].currentTime>0) out.playing=true; }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    try{\n" +
        "      var els=doc.querySelectorAll(\"a,button,div,span,img,svg,[role='button'],[onclick],\" +\n" +
        "        \"[class*='play'],[class*='Play'],[class*='dialog'],[class*='Dialog'],\" +\n" +
        "        \"[class*='overlay'],[class*='poster'],[aria-label],[title]\");\n" +
        "      for(var j=0;j<els.length;j++){\n" +
        "        var el=els[j];\n" +
        "        var r=el.getBoundingClientRect?el.getBoundingClientRect():null;\n" +
        "        if(!r||r.width<16||r.height<16) continue;\n" +
        "        var cls=(el.className&&el.className.baseVal!==undefined)?el.className.baseVal:(el.className||'');\n" +
        "        var lbl=((el.getAttribute&&(el.getAttribute('aria-label')||el.getAttribute('title')))||'');\n" +
        "        var t=String((el.innerText||el.textContent||'')+' '+cls+' '+(el.id||'')+' '+lbl)\n" +
        "          .replace(/\\s+/g,' ');\n" +
        "        // The overlay is what tells us the session is still paused, so\n" +
        "        // note it even when it is too large to be a sensible target.\n" +
        "        if(strong.test(t)) out.dlg=true;\n" +
        "        if(r.width>1600||r.height>1200) continue;\n" +
        "        var score=0;\n" +
        "        if(strong.test(t)) score=(r.width<400&&r.height<400)?9:8;\n" +
        "        else if(weak.test(t)) score=(r.width<220&&r.height<220)?7:5;\n" +
        "        if(score===0) continue;\n" +
        "        offer(score,ox+r.left+r.width/2,oy+r.top+r.height/2,t.substring(0,60));\n" +
        "        if(doClick&&!out.clicked){\n" +
        "          try{ fire(el,doc,r.left+r.width/2,r.top+r.height/2); out.clicked=t.substring(0,60); }catch(e){}\n" +
        "        }\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    try{\n" +
        "      var cs=doc.querySelectorAll('canvas');\n" +
        "      out.canvas+=cs.length;\n" +
        "      for(var c=0;c<cs.length;c++){\n" +
        "        try{ var rc=cs[c].getBoundingClientRect();\n" +
        "          if(rc.width>200&&rc.height>150) offer(2,ox+rc.left+rc.width/2,oy+rc.top+rc.height/2,'canvas');\n" +
        "        }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    try{\n" +
        "      var fs=doc.querySelectorAll('iframe,frame');\n" +
        "      for(var k=0;k<fs.length;k++){\n" +
        "        out.frames++;\n" +
        "        var rf=null;\n" +
        "        try{ rf=fs[k].getBoundingClientRect(); }catch(e){}\n" +
        "        if(rf&&rf.width>200&&rf.height>150) offer(1,ox+rf.left+rf.width/2,oy+rf.top+rf.height/2,'frame');\n" +
        "        // A cross-origin frame throws here, which is exactly the case a\n" +
        "        // real touch exists for: its centre was offered just above.\n" +
        "        try{ var d=fs[k].contentDocument;\n" +
        "          if(d) scan(d,depth+1,ox+(rf?rf.left:0),oy+(rf?rf.top:0)); }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "  }\n" +
        "  scan(document,0,0,0);\n" +
        "  return JSON.stringify(out);\n" +
        "})();";
    }
}
