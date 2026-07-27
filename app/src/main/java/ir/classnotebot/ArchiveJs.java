package ir.classnotebot;

/**
 * The archive table has no text button at all: the play control is an icon in
 * the نحوه نمایش آرشیو column. Matching by visible text can therefore never
 * work there, so these scripts locate the table, pick a row, and click the most
 * play-like control inside it.
 */
public class ArchiveJs {

    /** Shared code that finds the جلسات برگزار شده table and its data rows. */
    private static final String FINDER =
            "window.__cnb.archiveTable = function(){\n" +
            "  var wanted = ['\\u0639\\u0646\\u0648\\u0627\\u0646 \\u062c\\u0644\\u0633\\u0647',\n" +
            "    '\\u0646\\u062d\\u0648\\u0647 \\u0646\\u0645\\u0627\\u06cc\\u0634',\n" +
            "    '\\u062c\\u0644\\u0633\\u0627\\u062a \\u0628\\u0631\\u06af\\u0632\\u0627\\u0631'];\n" +
            "  var tables = document.querySelectorAll('table');\n" +
            "  for(var i=0;i<tables.length;i++){\n" +
            "    var t = window.__cnb.norm(tables[i].innerText||'');\n" +
            "    for(var w=0;w<wanted.length;w++){\n" +
            "      if(t.indexOf(window.__cnb.norm(wanted[w]))>=0) return tables[i];\n" +
            "    }\n" +
            "  }\n" +
            "  return null;\n" +
            "};\n" +
            "window.__cnb.archiveRows = function(tbl){\n" +
            "  var rows = tbl.querySelectorAll('tr');\n" +
            "  var out = [];\n" +
            "  for(var i=0;i<rows.length;i++){\n" +
            "    if(rows[i].querySelectorAll('td').length===0) continue;\n" +
            "    out.push(rows[i]);\n" +
            "  }\n" +
            "  return out;\n" +
            "};\n" +
            "window.__cnb.describe = function(el){\n" +
            "  var img = el.querySelector ? el.querySelector('img') : null;\n" +
            "  return [el.tagName,\n" +
            "    (el.className||'').toString().substring(0,40),\n" +
            "    (el.getAttribute&&(el.getAttribute('href')||el.getAttribute('title')||'')||'').substring(0,60),\n" +
            "    (img&&img.src?img.src.substring(img.src.length-30):'')].join('|');\n" +
            "};\n" +
            "window.__cnb.rowControls = function(row){\n" +
            "  var out = [];\n" +
            "  var els = row.querySelectorAll(\"a,button,img,i,[onclick],[role='button']\");\n" +
            "  for(var i=0;i<els.length;i++){ if(window.__cnb.visible(els[i])) out.push(els[i]); }\n" +
            "  return out;\n" +
            "};\n";

    /**
     * Clicks the play control of one archive row.
     *
     * @param rowIndex 1-based row number, or -1 for the last (newest) row.
     */
    public static String clickArchiveRow(int rowIndex) {
        return Automation.HELPERS + FINDER +
                "(function(){\n" +
                "  var tbl = window.__cnb.archiveTable();\n" +
                "  if(!tbl) return JSON.stringify({ok:false, reason:'no-table'});\n" +
                "  var rows = window.__cnb.archiveRows(tbl);\n" +
                "  if(rows.length===0) return JSON.stringify({ok:false, reason:'no-rows'});\n" +
                "  var want = " + rowIndex + ";\n" +
                "  var row = (want<0) ? rows[rows.length-1]\n" +
                "    : rows[Math.min(Math.max(want-1,0), rows.length-1)];\n" +
                "  var ctrls = window.__cnb.rowControls(row);\n" +
                "  if(ctrls.length===0) return JSON.stringify({ok:false, reason:'no-controls'});\n" +
                "  var best = null;\n" +
                "  var re = /play|archive|view|record|recording|pakhsh/i;\n" +
                "  for(var i=0;i<ctrls.length;i++){\n" +
                "    var d = window.__cnb.describe(ctrls[i]);\n" +
                "    if(re.test(d)){ best = ctrls[i]; break; }\n" +
                "  }\n" +
                "  if(!best){\n" +
                "    // No hint in the markup: the play icon sits in the last cell.\n" +
                "    var cells = row.querySelectorAll('td');\n" +
                "    for(var c=cells.length-1;c>=0 && !best;c--){\n" +
                "      var inner = window.__cnb.rowControls(cells[c]);\n" +
                "      if(inner.length>0) best = inner[0];\n" +
                "    }\n" +
                "  }\n" +
                "  if(!best) best = ctrls[0];\n" +
                "  var target = best;\n" +
                "  if(target.tagName==='IMG' || target.tagName==='I'){\n" +
                "    var a = target.closest('a,button,[onclick]');\n" +
                "    if(a) target = a;\n" +
                "  }\n" +
                "  target.scrollIntoView({block:'center'});\n" +
                "  target.click();\n" +
                "  return JSON.stringify({ok:true, rows:rows.length,\n" +
                "    clicked:window.__cnb.describe(target)});\n" +
                "})();";
    }

    /** Reports every archive row and every control inside it, for diagnosis. */
    public static String probeArchive() {
        return Automation.HELPERS + FINDER +
                "(function(){\n" +
                "  var tbl = window.__cnb.archiveTable();\n" +
                "  if(!tbl) return JSON.stringify({found:false});\n" +
                "  var rows = window.__cnb.archiveRows(tbl);\n" +
                "  var out = [];\n" +
                "  for(var i=0;i<rows.length && i<10;i++){\n" +
                "    var ctrls = window.__cnb.rowControls(rows[i]);\n" +
                "    var cs = [];\n" +
                "    for(var j=0;j<ctrls.length && j<8;j++){ cs.push(window.__cnb.describe(ctrls[j])); }\n" +
                "    out.push({row:i+1,\n" +
                "      text:window.__cnb.norm(rows[i].innerText||'').substring(0,120),\n" +
                "      controls:cs});\n" +
                "  }\n" +
                "  return JSON.stringify({found:true, rowCount:rows.length, rows:out});\n" +
                "})();";
    }
}
