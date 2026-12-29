// MarkdownFx's page runtime, given to WebKit by MarkdownView, never loaded by the page. See LOCAL-ONLY.md.
// update(): the body changes, the page stays. Local images arrive as data: addresses, each once, and those the
// document no longer uses are dropped. Mermaid diagrams are drawn after typing pauses, cached by source and theme, and
// only ever hold what Mermaid drew, with no outside references.
// The scroll: each change keeps where the reader was, again as diagrams and images arrive and change the page's
// height, until the reader scrolls, or the view scrolls to the caret.
window.__markdownfx = (function () {
  var images = {};
  var drawn = {};
  var drawnCount = 0;
  var mermaidTheme = 'default';
  var initializedTheme = null;
  var generation = 0;
  var timer = null;
  var counter = 0;

  var scrollTop = function () {
    return document.documentElement.scrollTop || document.body.scrollTop;
  };

  var maxScroll = function () {
    var root = document.documentElement;
    return Math.max(0, Math.max(root.scrollHeight, document.body.scrollHeight) - window.innerHeight);
  };

  // Where the reader was before the last change, while it's still to be kept; null once they've moved.
  var wanted = null;
  // Where this script last put the scroll.
  var placed = -1;

  var restore = function () {
    if (wanted === null) {
      return;
    }
    document.documentElement.scrollTop = document.body.scrollTop = wanted;
    placed = scrollTop();
  };

  var restoreLater = function () {
    restore();
    window.requestAnimationFrame(restore);
  };

  // Where the reader is now: unless the page is only too short for now to reach the place still being kept.
  var keepScroll = function () {
    var now = scrollTop();
    if (wanted === null || !(wanted > now && now >= maxScroll() - 1)) {
      wanted = now;
    }
  };

  // The reader, or the caret, moved: nothing restores the old place any more.
  var stopKeeping = function () {
    wanted = null;
  };

  ['wheel', 'mousedown', 'keydown', 'touchstart'].forEach(function (type) {
    window.addEventListener(type, stopKeeping, true);
  });
  window.addEventListener('scroll', function () {
    var now = scrollTop();
    // Not this script's doing, and not the page being too short for now: the reader scrolled
    if (wanted !== null && Math.abs(now - placed) > 1 && now < maxScroll() - 1) {
      stopKeeping();
    }
  }, true);

  // Any media element lets go of what it holds: removing it, or replacing the body, wouldn't. The page is given none,
  // and its policy loads none, but whatever got in is released all the same.
  var releaseMedia = function () {
    var media = document.querySelectorAll('audio, video');
    for (var i = 0; i < media.length; i++) {
      try {
        media[i].pause();
        media[i].removeAttribute('src');
        var sources = media[i].querySelectorAll('source');
        for (var j = 0; j < sources.length; j++) {
          sources[j].removeAttribute('src');
        }
        media[i].load();
      } catch (e) {
        // Released as far as it goes
      }
    }
  };

  // Before the view goes: nothing kept, nothing waiting
  var release = function () {
    releaseMedia();
    if (timer !== null) {
      window.clearTimeout(timer);
      timer = null;
    }
    generation++;
    wanted = null;
  };

  var update = function (html, more, keep, theme) {
    var kept = {};
    for (var k = 0; k < keep.length; k++) {
      if (Object.prototype.hasOwnProperty.call(images, keep[k])) {
        kept[keep[k]] = images[keep[k]];
      }
    }
    for (var key in more) {
      if (Object.prototype.hasOwnProperty.call(more, key)) {
        kept[key] = more[key];
      }
    }
    images = kept;
    mermaidTheme = theme;
    keepScroll();
    releaseMedia();
    document.body.innerHTML = html;
    var locals = document.querySelectorAll('img[data-local]');
    for (var i = 0; i < locals.length; i++) {
      var data = images[locals[i].getAttribute('data-local')];
      // Only data: addresses: anything else stays empty
      if (typeof data === 'string' && data.indexOf('data:image/') === 0) {
        locals[i].addEventListener('load', restore);
        locals[i].setAttribute('src', data);
      }
    }
    diagrams();
    restoreLater();
  };

  // Audio and video are played by the view, outside the page: a placeholder says only its place in the view's list,
  // and asks for it by that, as text, like links. The page itself has no media address and loads no media.
  var mediaButton = function (target) {
    while (target && target.getAttribute) {
      if (target.getAttribute('role') === 'button' && /^[0-9]+$/.test(target.getAttribute('data-media') || '')) {
        return target;
      }
      target = target.parentNode;
    }
    return null;
  };
  var askToPlay = function (e) {
    var button = mediaButton(e.target);
    if (button) {
      e.preventDefault();
      e.stopPropagation();
      window.alert('markdownfx:play:' + button.getAttribute('data-media'));
    }
  };
  document.addEventListener('click', askToPlay);
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Enter' || e.key === ' ' || e.keyCode === 13 || e.keyCode === 32) {
      askToPlay(e);
    }
  });
  // Which placeholder is playing, if any
  var playing = function (index) {
    var buttons = document.querySelectorAll('.markdownfx-media[data-media]');
    for (var i = 0; i < buttons.length; i++) {
      var on = buttons[i].getAttribute('data-media') === String(index);
      buttons[i].className = on ? 'markdownfx-media markdownfx-playing' : 'markdownfx-media';
      buttons[i].setAttribute('aria-pressed', on ? 'true' : 'false');
    }
  };

  // Localhost images Java has read since the body was put in: only data: images, only where the body has a place
  var addImages = function (more) {
    var locals = document.querySelectorAll('img[data-local]');
    for (var key in more) {
      if (!Object.prototype.hasOwnProperty.call(more, key)) {
        continue;
      }
      var data = more[key];
      if (typeof data !== 'string' || data.indexOf('data:image/') !== 0) {
        continue;
      }
      images[key] = data;
      for (var i = 0; i < locals.length; i++) {
        if (locals[i].getAttribute('data-local') === key) {
          locals[i].addEventListener('load', restore);
          locals[i].classList.remove('markdownfx-pending');
          locals[i].setAttribute('src', data);
        }
      }
    }
    restoreLater();
  };

  var setTheme = function (css, theme) {
    keepScroll();
    document.getElementById('markdownfx-theme').textContent = css;
    mermaidTheme = theme;
    var divs = document.querySelectorAll('div.markdownfx-diagram');
    for (var i = 0; i < divs.length; i++) {
      showSource(divs[i]);
    }
    diagrams();
    restoreLater();
  };

  var sourceOf = function (div) {
    if (!div.hasAttribute('data-source')) {
      div.setAttribute('data-source', div.textContent);
    }
    return div.getAttribute('data-source');
  };

  var showSource = function (div) {
    var source = sourceOf(div);
    div.removeAttribute('data-drawn');
    div.className = 'markdownfx-diagram';
    div.textContent = '';
    var pre = document.createElement('pre');
    pre.className = 'markdownfx-diagram-source';
    pre.textContent = source;
    div.appendChild(pre);
  };

  var keyOf = function (source) {
    return mermaidTheme + '\n' + source;
  };

  // Puts in what's drawn already. True if some still need drawing.
  var apply = function () {
    var divs = document.querySelectorAll('div.markdownfx-diagram');
    var waiting = false;
    for (var i = 0; i < divs.length; i++) {
      var div = divs[i];
      var key = keyOf(sourceOf(div));
      if (div.getAttribute('data-drawn') === key) {
        continue;
      }
      var known = drawn[key];
      if (known === undefined) {
        waiting = true;
      } else if (known.svg !== undefined) {
        div.innerHTML = known.svg;
        div.className = 'markdownfx-diagram drawn';
        div.setAttribute('data-drawn', key);
      } else {
        showSource(div);
        var error = document.createElement('div');
        error.className = 'markdownfx-error';
        error.textContent = 'Diagram not drawn: ' + known.error;
        div.appendChild(error);
        div.setAttribute('data-drawn', key);
      }
    }
    return waiting;
  };

  var diagrams = function () {
    if (!window.mermaid || !apply()) {
      return;
    }
    if (timer !== null) {
      clearTimeout(timer);
    }
    timer = setTimeout(drawWaiting, 300);
  };

  var configure = function () {
    if (initializedTheme === mermaidTheme) {
      return;
    }
    window.mermaid.initialize({
      startOnLoad: false,
      securityLevel: 'strict',
      theme: mermaidTheme,
      htmlLabels: false,
      flowchart: { htmlLabels: false },
      suppressErrorRendering: true,
      // What diagrams may not change with their own settings
      secure: ['secure', 'securityLevel', 'startOnLoad', 'maxTextSize', 'suppressErrorRendering', 'maxEdges',
        'theme', 'themeCSS', 'themeVariables', 'fontFamily', 'altFontFamily', 'htmlLabels', 'flowchart', 'look',
        'icons', 'iconPacks']
    });
    initializedTheme = mermaidTheme;
  };

  var drawWaiting = function () {
    timer = null;
    var mine = ++generation;
    configure();
    var divs = document.querySelectorAll('div.markdownfx-diagram');
    var sources = [];
    for (var i = 0; i < divs.length; i++) {
      var source = sourceOf(divs[i]);
      if (drawn[keyOf(source)] === undefined && sources.indexOf(source) < 0) {
        sources.push(source);
      }
    }
    var chain = Promise.resolve();
    sources.forEach(function (source) {
      chain = chain.then(function () {
        if (mine !== generation) {
          return;
        }
        return draw(source);
      });
    });
    chain.then(function () {
      if (mine === generation) {
        apply();
        restoreLater();
      }
    });
  };

  var remember = function (key, result) {
    if (drawnCount > 200) {
      drawn = {};
      drawnCount = 0;
    }
    drawn[key] = result;
    drawnCount++;
  };

  var draw = function (source) {
    var key = keyOf(source);
    var id = 'markdownfx-diagram-' + (++counter);
    var tidy = function () {
      var leftovers = [document.getElementById(id), document.getElementById('d' + id)];
      for (var i = 0; i < leftovers.length; i++) {
        if (leftovers[i] && leftovers[i].parentNode) {
          leftovers[i].parentNode.removeChild(leftovers[i]);
        }
      }
    };
    try {
      return window.mermaid.render(id, source).then(function (result) {
        tidy();
        remember(key, clean(result.svg));
      }, function (e) {
        tidy();
        remember(key, { error: (e && e.message) ? e.message : String(e) });
      });
    } catch (e) {
      tidy();
      remember(key, { error: (e && e.message) ? e.message : String(e) });
      return Promise.resolve();
    }
  };

  var outside = /url\s*\(\s*['"]?\s*(?!#|data:)|@import/i;

  // {svg}: what Mermaid drew, with no reference to anything outside it, or {error}: why it isn't shown.
  var clean = function (svg) {
    var parsed = new DOMParser().parseFromString(svg, 'image/svg+xml');
    if (parsed.getElementsByTagName('parsererror').length > 0) {
      return { error: 'Mermaid drew something that isn\'t SVG' };
    }
    var all = parsed.getElementsByTagName('*');
    for (var i = 0; i < all.length; i++) {
      var element = all[i];
      if (element.localName === 'style' && outside.test(element.textContent)) {
        return { error: 'its styles refer to something outside the page' };
      }
      if (element.localName === 'script' || element.localName === 'iframe') {
        return { error: 'it has a ' + element.localName + ' in it' };
      }
      if (element.localName === 'foreignObject') {
        return { error: 'it has HTML in it, which isn\'t shown' };
      }
      for (var j = element.attributes.length - 1; j >= 0; j--) {
        var attribute = element.attributes[j];
        var name = attribute.localName.toLowerCase();
        var value = attribute.value.trim();
        if (name.indexOf('on') === 0) {
          element.removeAttributeNode(attribute);
        } else if ((name === 'href' || name === 'src') && value.charAt(0) !== '#') {
          element.removeAttributeNode(attribute);
        } else if (name === 'style' && outside.test(value)) {
          element.removeAttributeNode(attribute);
        }
      }
    }
    return { svg: new XMLSerializer().serializeToString(parsed.documentElement) };
  };

  // Right after mermaid.min.js runs, before anything else can: no drawing on its own, and the settings above.
  var mermaidLoaded = function () {
    initializedTheme = null;
    configure();
  };

  return {
    update: update,
    addImages: addImages,
    release: release,
    mermaidLoaded: mermaidLoaded,
    setTheme: setTheme,
    stopKeeping: stopKeeping,
    playing: playing,
    // For MarkdownViewIT
    imageKeys: function () { return Object.keys(images).sort().join('\n'); }
  };
})();
