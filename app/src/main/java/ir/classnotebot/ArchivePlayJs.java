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
 * Two things were learned the hard way on the real site:
 *
 *  1. Scripted events are refused. element.click(), and even a full
 *     pointerdown/mousedown/mouseup/click sequence, leave the overlay exactly
 *     where it was. The keyboard is useless too: the player has no space bar
 *     shortcut, so only a genuine press on the button starts the session.
 *  2. Because of that, AutoRunner has to send the WebView a real touch event,
 *     and a touch needs a target in screen coordinates. Aiming at the middle of
 *     the view is a guess that misses whenever the page is laid out
 *     differently.
 *
 * So this script's most useful job is no longer clicking: it is reporting.
 * It hunts the play control down through the frames, translates its centre into
 * top-document coordinates, and returns that point together with the size of
 * the viewport it belongs to. AutoRunner turns those two numbers into a real
 * touch at exactly the right spot.
 *
 * Pressing play twice would pause the session again, so the caller asks for a
 * scripted click only on some attempts and merely watches on the others.
 */
public class ArchivePlayJs {

    /**
     * Starts, or just inspects, the archive player.
     *
     * @param click true to also attempt a scripted press, false to only look.
     * @return JSON: {media,playing,cur,dur,clicked,canvas,frames,bx,by,pw,ph,best}
     *         cur and dur are whole seconds; dur is what tells the caller how
     *         long this session will take.
     *         bx and by are the centre of the play control in CSS pixels of the
     *         top document, and pw/ph are that document's viewport size, so the
     *         caller can scale the point onto the WebView. bx is -1 when no
     *         candidate was found at all.
     */
    public static String startPlayback(boolean click) {
        return "(function(){\n" +
        "  var doClick = " + (click ? "true" : "false") + ";\n" +
        "  var out={media:0,playing:false,cur:0,dur:0,clicked:null,canvas:0,frames:0,\n" +
        "    bx:-1,by:-1,pw:0,ph:0,best:null};\n" +
        "  try{ out.pw=Math.floor(window.innerWidth); out.ph=Math.floor(window.innerHeight); }catch(e){}\n" +
        "  var re=/play recording|play|resume|\\u067e\\u062e\\u0634|\\u0634\\u0631\\u0648\\u0639/i;\n" +
        "  var bestScore=-1;\n" +
        "  function offer(score,x,y,what){\n" +
        "    if(score>bestScore){ bestScore=score; out.bx=Math.floor(x); out.by=Math.floor(y);\n" +
        "      out.best=String(what).substring(0,60); }\n" +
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
        "        try{ var rm=m[i].getBoundingClientRect();\n" +
        "          if(rm.width>40&&rm.height>40) offer(1,ox+rm.left+rm.width/2,oy+rm.top+rm.height/2,'media');\n" +
        "        }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    try{\n" +
        "      var els=doc.querySelectorAll(\"a,button,div,span,img,svg,[role='button'],[onclick],\" +\n" +
        "        \"[class*='play'],[class*='Play'],[class*='overlay'],[class*='poster'],\" +\n" +
        "        \"[id*='play'],[id*='Play'],[aria-label],[title]\");\n" +
        "      for(var j=0;j<els.length;j++){\n" +
        "        var el=els[j];\n" +
        "        var r=el.getBoundingClientRect?el.getBoundingClientRect():null;\n" +
        "        if(!r||r.width<16||r.height<16||r.width>1600||r.height>1200) continue;\n" +
        "        var cls=(el.className&&el.className.baseVal!==undefined)?el.className.baseVal:(el.className||'');\n" +
        "        var t=((el.innerText||el.textContent||'')+' '+cls+' '+(el.id||'')+' '+\n" +
        "          ((el.getAttribute&&(el.getAttribute('aria-label')||el.getAttribute('title')))||''));\n" +
        "        t=String(t).replace(/\\s+/g,' ').substring(0,120);\n" +
        "        if(!re.test(t)) continue;\n" +
        "        var cx=ox+r.left+r.width/2, cy=oy+r.top+r.height/2;\n" +
        "        var score=5;\n" +
        "        if(/play recording/i.test(t)) score=9;\n" +
        "        else if(r.width<220&&r.height<220) score=7;\n" +
        "        offer(score,cx,cy,t);\n" +
        "        if(doClick&&!out.playing&&!out.clicked){\n" +
        "          try{ fire(el,doc,r.left+r.width/2,r.top+r.height/2); out.clicked=t.substring(0,60); }catch(e){}\n" +
        "        }\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    try{\n" +
        "      var cs=doc.querySelectorAll('canvas');\n" +
        "      out.canvas+=cs.length;\n" +
        "      for(var c=0;c<cs.length;c++){\n" +
        "        try{ var rc=cs[c].getBoundingClientRect();\n" +
        "          if(rc.width>120&&rc.height>120) offer(2,ox+rc.left+rc.width/2,oy+rc.top+rc.height/2,'canvas');\n" +
        "        }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    try{\n" +
        "      var fs=doc.querySelectorAll('iframe,frame');\n" +
        "      for(var k=0;k<fs.length;k++){\n" +
        "        out.frames++;\n" +
        "        var rf=null;\n" +
        "        try{ rf=fs[k].getBoundingClientRect(); }catch(e){}\n" +
        "        if(rf&&rf.width>200&&rf.height>150){\n" +
        "          offer(3,ox+rf.left+rf.width/2,oy+rf.top+rf.height/2,'frame');\n" +
        "        }\n" +
        "        // A cross-origin frame throws here, which is precisely the case\n" +
        "        // a real touch exists for: its centre was offered just above.\n" +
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
