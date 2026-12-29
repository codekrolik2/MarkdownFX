// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be
// found in the LICENSE file.
// Adapted from processLinks.js of IntelliJ IDEA Community Edition's Markdown plugin (idea/193.7288.26): renamed, and
// links go to MarkdownFx's bridge. Links in the page never navigate it: those to an anchor scroll to it, and the
// others are handed to the view.
(function () {
  var open = function (href) {
    var bridge = window.MarkdownFxBridge;
    if (bridge) {
      bridge.openLink(href);
    }
  };

  window.document.onclick = function (e) {
    var target = e.target;
    while (target && target.tagName !== 'A') {
      target = target.parentNode;
    }
    if (!target || !target.hasAttribute('href')) {
      return true;
    }
    e.preventDefault();
    e.stopPropagation();
    var href = target.getAttribute('href');
    if (href.charAt(0) === '#') {
      var element = window.document.getElementById(decodeURIComponent(href.substring(1)));
      if (element) {
        element.scrollIntoView();
      }
    } else if (href !== '') {
      open(target.href);
    }
    return false;
  };
})();
