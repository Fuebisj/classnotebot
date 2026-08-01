package ir.classnotebot;

import org.json.JSONObject;

/**
 * The two pieces of JavaScript behind the saved login.
 *
 * The site uses a fixed password and no CAPTCHA, which is the only reason this
 * can work at all: a one time code or an image challenge would need a human.
 *
 * Values are written through the native value setter and followed by real input
 * and change events, because a framework driven form ignores a plain
 * element.value assignment and would submit an empty field.
 */
public class LoginJs {

    private LoginJs() {
    }

    /** Fills the login form with the saved values and submits it. */
    public static String fillAndSubmit(String user, String pass) {
        String u = JSONObject.quote(user == null ? "" : user);
        String p = JSONObject.quote(pass == null ? "" : pass);
        return "(function(){try{"
                + "var pw=document.querySelector(\"input[type='password']\");"
                + "if(!pw){return 'no-form';}"
                + "var form=pw.form;"
                + "var ins=form?form.querySelectorAll('input'):document.querySelectorAll('input');"
                + "var un=null;"
                + "for(var i=0;i<ins.length;i++){"
                + "var t=(ins[i].type||'text').toLowerCase();"
                + "if(t==='text'||t==='email'||t==='tel'){un=ins[i];break;}}"
                + "function set(el,v){try{"
                + "var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el),'value');"
                + "if(d&&d.set){d.set.call(el,v);}else{el.value=v;}"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                + "}catch(e){el.value=v;}}"
                + "if(un){set(un," + u + ");}"
                + "set(pw," + p + ");"
                + "var btn=null;"
                + "if(form){btn=form.querySelector(\"input[type='submit'],button[type='submit'],button\");}"
                + "if(!btn){btn=document.querySelector(\"input[type='submit'],button[type='submit']\");}"
                + "setTimeout(function(){try{if(btn){btn.click();}else if(form){form.submit();}}catch(e){}},400);"
                + "return un?'filled':'filled-no-username';"
                + "}catch(e){return 'error:'+e;}})()";
    }

    /**
     * Watches the login form and hands what was typed to the app, so the first
     * manual sign in is enough and nothing has to be typed twice.
     */
    public static String watchSubmit() {
        return "(function(){try{"
                + "if(window.__cnbAuthHook){return 'already';}"
                + "window.__cnbAuthHook=1;"
                + "function grab(){try{"
                + "var pw=document.querySelector(\"input[type='password']\");"
                + "if(!pw||!pw.value){return;}"
                + "var form=pw.form;"
                + "var ins=form?form.querySelectorAll('input'):document.querySelectorAll('input');"
                + "var u='';"
                + "for(var i=0;i<ins.length;i++){"
                + "var t=(ins[i].type||'text').toLowerCase();"
                + "if((t==='text'||t==='email'||t==='tel')&&ins[i].value){u=ins[i].value;break;}}"
                + "if(window.cnbAuth&&window.cnbAuth.captured){window.cnbAuth.captured(u,pw.value);}"
                + "}catch(e){}}"
                + "document.addEventListener('submit',function(){grab();},true);"
                + "document.addEventListener('click',function(e){"
                + "var t=e.target;if(!t){return;}"
                + "var tag=(t.tagName||'').toLowerCase();"
                + "var ty=(t.type||'').toLowerCase();"
                + "if(ty==='submit'||tag==='button'){setTimeout(grab,0);}"
                + "},true);"
                + "document.addEventListener('keydown',function(e){"
                + "if(e.key==='Enter'){setTimeout(grab,0);}},true);"
                + "return 'hooked';"
                + "}catch(e){return 'error:'+e;}})()";
    }
}
