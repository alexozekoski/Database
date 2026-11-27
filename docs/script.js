/* UniversalJDBC documentation - behaviour (dialect demo, syntax colouring, copy buttons, step rail). */
(function () {
  "use strict";

  /* ---------- Dialect demo data: real output of Query.toString() for each dialect ---------- */

  var Q = { pg: "\"", my: "`", lite: "\"" };

  function id(dialect, name) {
    var q = Q[dialect];
    return name.split(".").map(function (part) { return q + part + q; }).join(".");
  }

  function ident(dialect, name) {
    return '<span class="ident">' + escapeHtml(id(dialect, name)) + "</span>";
  }

  var EXAMPLES = {
    page: {
      java: 'db.query().table("users")\n    .select("id", "name")\n    .where("city", "Recife")\n    .where("age", ">=", 18)\n    .orderByDesc("id")\n    .limit(20).offset(40);',
      sql: function (d) {
        return "SELECT " + ident(d, "users.id") + ", " + ident(d, "users.name") + "\n" +
          "FROM " + ident(d, "users") + "\n" +
          "WHERE " + ident(d, "users.city") + " = ?\n" +
          "  AND " + ident(d, "users.age") + " &gt;= ?\n" +
          "ORDER BY " + ident(d, "users.id") + " DESC\n" +
          "LIMIT ? OFFSET ?";
      },
      params: ['"Recife"', "18", "20", "40"],
      note: {
        pg: "Values never touch the SQL text: they travel as JDBC parameters.",
        my: "MySQL quotes names with backticks; the parameters are the same.",
        lite: "SQLite uses double quotes like PostgreSQL; the parameters are the same."
      }
    },
    skip: {
      java: 'db.query().table("users")\n    .orderByAsc("id")\n    .offset(100);',
      sql: function (d) {
        var limit = d === "my" ? "<mark>LIMIT 18446744073709551615</mark> " : d === "lite" ? "<mark>LIMIT -1</mark> " : "";
        return "SELECT *\nFROM " + ident(d, "users") + "\nORDER BY " + ident(d, "users.id") + " ASC\n" + limit + "OFFSET ?";
      },
      params: ["100"],
      note: {
        pg: "PostgreSQL accepts OFFSET on its own.",
        my: "MySQL needs a LIMIT before OFFSET, so the largest unsigned value is added.",
        lite: "SQLite needs a LIMIT before OFFSET; -1 means no limit."
      }
    },
    ilike: {
      java: 'db.query().table("users")\n    .where("name", "ILIKE", "ana%");',
      sql: function (d) {
        if (d !== "pg") {
          return null;
        }
        return "SELECT *\nFROM " + ident(d, "users") + "\nWHERE " + ident(d, "users.name") + " <mark>ILIKE</mark> ?";
      },
      error: "IllegalArgumentException: Unsupported SQL operator: ILIKE",
      params: ['"ana%"'],
      note: {
        pg: "ILIKE is a PostgreSQL operator.",
        my: "Operators outside the dialect's whitelist are rejected before anything reaches the server.",
        lite: "Operators outside the dialect's whitelist are rejected before anything reaches the server."
      }
    },
    drop: {
      java: 'db.getDialect().dropTable("users");',
      sql: function (d) {
        return "DROP TABLE IF EXISTS " + ident(d, "users") + (d === "pg" ? " <mark>CASCADE</mark>" : "");
      },
      params: [],
      note: {
        pg: "CASCADE also removes views and constraints that depend on the table.",
        my: "Plain DROP TABLE IF EXISTS with a backtick-quoted name.",
        lite: "Plain DROP TABLE IF EXISTS; SQLite has no CASCADE."
      }
    }
  };

  /* ---------- Syntax colouring (tiny, purpose-built for the samples on this page) ---------- */

  var JAVA_KEYWORDS = /^(public|private|protected|class|extends|implements|new|return|if|else|for|while|try|catch|finally|throw|throws|true|false|null|void|boolean|char|int|long|double|static|final|this|super|import|package)$/;

  function escapeHtml(text) {
    return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  }

  function highlightJava(source) {
    var pattern = /(\/\/[^\n]*|\/\*[\s\S]*?\*\/)|("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])')|(@[A-Za-z]+)|\b(\d+(?:\.\d+)?L?)\b|\b([A-Za-z_][A-Za-z0-9_]*)\b/g;
    var out = "";
    var last = 0;
    var match;
    while ((match = pattern.exec(source)) !== null) {
      out += escapeHtml(source.slice(last, match.index));
      var token = match[0];
      if (match[1]) {
        out += '<span class="tok-comment">' + escapeHtml(token) + "</span>";
      } else if (match[2]) {
        out += '<span class="tok-string">' + escapeHtml(token) + "</span>";
      } else if (match[3]) {
        out += '<span class="tok-annotation">' + escapeHtml(token) + "</span>";
      } else if (match[4]) {
        out += '<span class="tok-number">' + escapeHtml(token) + "</span>";
      } else if (JAVA_KEYWORDS.test(token)) {
        out += '<span class="tok-keyword">' + token + "</span>";
      } else if (/^[A-Z][A-Za-z0-9_]*$/.test(token)) {
        out += '<span class="tok-type">' + token + "</span>";
      } else {
        out += token;
      }
      last = pattern.lastIndex;
    }
    return out + escapeHtml(source.slice(last));
  }

  function highlightShell(source) {
    return source.split("\n").map(function (line) {
      var hash = line.indexOf("#");
      if (hash < 0) {
        return escapeHtml(line);
      }
      return escapeHtml(line.slice(0, hash)) + '<span class="tok-comment">' + escapeHtml(line.slice(hash)) + "</span>";
    }).join("\n");
  }

  function colourise(root) {
    root.querySelectorAll("code.lang-java").forEach(function (el) {
      el.innerHTML = highlightJava(el.textContent);
    });
    root.querySelectorAll("code.lang-shell").forEach(function (el) {
      el.innerHTML = highlightShell(el.textContent);
    });
  }

  /* ---------- Dialect demo ---------- */

  function setupPrism() {
    var prism = document.querySelector(".prism");
    if (!prism) {
      return;
    }
    var javaEl = document.getElementById("prism-java");
    var sqlEl = document.getElementById("prism-sql");
    var paramsEl = document.getElementById("prism-params");
    var noteEl = document.getElementById("prism-note");
    var output = document.getElementById("prism-output");
    var caption = document.getElementById("prism-result-caption");
    var tabs = Array.prototype.slice.call(prism.querySelectorAll('[role="tab"]'));
    var exampleButtons = Array.prototype.slice.call(prism.querySelectorAll("[data-example]"));
    var state = { example: "page", dialect: "pg" };

    function render(flash) {
      var example = EXAMPLES[state.example];
      prism.setAttribute("data-dialect", state.dialect);
      javaEl.innerHTML = highlightJava(example.java);
      var sql = example.sql(state.dialect);
      var pre = sqlEl.parentNode;
      var error = output.querySelector(".prism-error");
      caption.textContent = sql === null ? "The library throws" : "The library sends";
      if (sql === null) {
        pre.hidden = true;
        if (!error) {
          error = document.createElement("p");
          error.className = "prism-error";
          output.insertBefore(error, paramsEl);
        }
        error.textContent = example.error;
        paramsEl.hidden = true;
      } else {
        pre.hidden = false;
        if (error) {
          error.remove();
        }
        sqlEl.innerHTML = sql;
        paramsEl.hidden = false;
        paramsEl.innerHTML = "<span>Bound parameters</span>" + (example.params.length
          ? example.params.map(function (p) { return '<span class="param">' + escapeHtml(p) + "</span>"; }).join("")
          : '<span class="param">none</span>');
      }
      noteEl.textContent = example.note[state.dialect];
      if (flash) {
        sqlEl.querySelectorAll("mark").forEach(function (mark) {
          mark.classList.remove("flash");
          void mark.offsetWidth;
          mark.classList.add("flash");
        });
      }
    }

    function selectTab(tab, focus) {
      tabs.forEach(function (t) {
        var selected = t === tab;
        t.setAttribute("aria-selected", selected ? "true" : "false");
        t.tabIndex = selected ? 0 : -1;
      });
      output.setAttribute("aria-labelledby", tab.id);
      state.dialect = tab.getAttribute("data-dialect");
      if (focus) {
        tab.focus();
      }
      render(true);
    }

    tabs.forEach(function (tab, index) {
      tab.addEventListener("click", function () {
        selectTab(tab, false);
      });
      tab.addEventListener("keydown", function (event) {
        var next = null;
        if (event.key === "ArrowRight") {
          next = tabs[(index + 1) % tabs.length];
        } else if (event.key === "ArrowLeft") {
          next = tabs[(index - 1 + tabs.length) % tabs.length];
        } else if (event.key === "Home") {
          next = tabs[0];
        } else if (event.key === "End") {
          next = tabs[tabs.length - 1];
        }
        if (next) {
          event.preventDefault();
          selectTab(next, true);
        }
      });
    });

    exampleButtons.forEach(function (button) {
      button.addEventListener("click", function () {
        exampleButtons.forEach(function (b) {
          b.setAttribute("aria-pressed", b === button ? "true" : "false");
        });
        state.example = button.getAttribute("data-example");
        render(true);
      });
    });

    render(false);
  }

  /* ---------- Copy buttons ---------- */

  function setupCopy() {
    if (!navigator.clipboard) {
      return;
    }
    document.querySelectorAll(".code").forEach(function (block) {
      var code = block.querySelector("code");
      var button = document.createElement("button");
      button.type = "button";
      button.className = "copy";
      button.textContent = "Copy";
      button.setAttribute("aria-label", "Copy code");
      button.addEventListener("click", function () {
        navigator.clipboard.writeText(code.textContent).then(function () {
          button.textContent = "Copied";
          setTimeout(function () { button.textContent = "Copy"; }, 1600);
        }, function () {
          button.textContent = "Press Ctrl+C";
        });
      });
      block.appendChild(button);
    });
  }

  /* ---------- Current step in the rail, current section in the top bar ---------- */

  function setupSpy() {
    if (!("IntersectionObserver" in window)) {
      return;
    }
    function watch(selector, links, attribute, value) {
      var map = {};
      links.forEach(function (link) {
        map[link.getAttribute("href").slice(1)] = link;
      });
      var observer = new IntersectionObserver(function (entries) {
        entries.forEach(function (entry) {
          if (entry.isIntersecting && map[entry.target.id]) {
            links.forEach(function (link) { link.removeAttribute(attribute); });
            map[entry.target.id].setAttribute(attribute, value);
          }
        });
      }, { rootMargin: "-30% 0px -60% 0px" });
      document.querySelectorAll(selector).forEach(function (el) { observer.observe(el); });
    }
    watch(".step", Array.prototype.slice.call(document.querySelectorAll(".rail a")), "aria-current", "step");
    watch("main > section[id]", Array.prototype.slice.call(document.querySelectorAll('.topnav a[href^="#"]')), "aria-current", "true");
  }

  document.addEventListener("DOMContentLoaded", function () {
    colourise(document);
    setupPrism();
    setupCopy();
    setupSpy();
  });
})();
