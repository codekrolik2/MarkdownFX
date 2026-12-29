// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be
// found in the LICENSE file.
// Adapted from processLinks.js of IntelliJ IDEA Community Edition's Markdown plugin (idea/193.7288.26): renamed, and
// links go to MarkdownFx as text, through alert(), with no Java object in the page; a play button inside a link plays
// rather than opening it. See LOCAL-ONLY.md.
// Links in the page never navigate it: those to an anchor scroll to it, and the others are handed to the view, as
// written: the view resolves them.
(function () {
  window.document.addEventListener('click', function (e) {
    var target = e.target;
    while (target && target.tagName !== 'A' && target.tagName !== 'a') {
      // A play button wins over a link around it: it's played, by markdownfx.js, and the link isn't followed
      if (target.getAttribute && target.getAttribute('role') === 'button' && target.hasAttribute('data-media')) {
        e.preventDefault();
        return;
      }
      target = target.parentNode;
    }
    if (!target || !target.getAttribute) {
      return;
    }
    e.preventDefault();
    e.stopPropagation();
    var href = target.getAttribute('href') || target.getAttribute('xlink:href');
    if (!href) {
      return;
    }
    if (href.charAt(0) === '#') {
      var element = window.document.getElementById(decodeURIComponent(href.substring(1)));
      if (element) {
        element.scrollIntoView();
      }
    } else {
      window.alert('markdownfx:open:' + href);
    }
  }, true);
  // No forms, and no dragging links or files onto the page
  window.document.addEventListener('submit', function (e) { e.preventDefault(); }, true);
  window.document.addEventListener('dragover', function (e) { e.preventDefault(); }, true);
  window.document.addEventListener('drop', function (e) { e.preventDefault(); }, true);
})();
