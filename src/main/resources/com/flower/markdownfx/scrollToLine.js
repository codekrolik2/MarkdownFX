// Scrolls to the last top-level block that starts at or before a line of the Markdown, to the top of the view.
(function (line) {
  var blocks = window.document.querySelectorAll('body > [data-line]');
  var found = null;
  for (var i = 0; i < blocks.length; i++) {
    if (parseInt(blocks[i].getAttribute('data-line'), 10) <= line) {
      found = blocks[i];
    } else {
      break;
    }
  }
  if (found) {
    found.scrollIntoView();
  } else {
    window.scrollTo(0, 0);
  }
})
