// What scripts written for a browser take for granted, and what CSS and forms do by themselves.
const wait = (ms) => new Promise((ok) => setTimeout(ok, ms)), $ = (what) => document.querySelector(what);
document.body.innerHTML = '<form id="f"><input name="a" value="1"><input type="checkbox" name="c" checked><select name="s"><option value="x">X</option><option value="y" selected>Y</option></select>'
  + '<textarea name="t">hey</textarea><button id="go">go</button></form><div id="list" style="height: 50px; overflow-y: auto">' + '<p style="height: 30px; margin: 0">row</p>'.repeat(10) + '</div>'
  + '<div id="box" class="a b" style="width: 100px; height: 40px">text</div><progress id="p" max="4" value="1"></progress><details id="d"><summary>more</summary><i>inside</i></details>&copy;&nbsp;';
page.window();
await wait(300);
const f = $('#f');
same('a form as data', Object.fromEntries(new FormData(f)), { a: '1', c: 'on', s: 'y', t: 'hey' });
same('its fields by name', [f.elements.a.value, f.elements.length, $('select').selectedIndex, $('select').options.length], ['1', 5, 1, 2]);
$('select').selectedIndex = 0; f.elements.a.value = '7'; await wait(50);
same('set by the program', [$('select').value, new FormData(f).get('a')], ['x', '7']);
f.reset(); await wait(50);
same('and as it was', [$('select').value, f.elements.a.value], ['y', '1']);
let sent = 0; f.addEventListener('submit', (e) => { e.preventDefault(); sent++; }); f.requestSubmit();
same('sent', sent, 1);
same('lists and :is of selectors', [document.querySelectorAll('input, select, textarea').length, document.querySelectorAll('form > :is(input, button):not([type=checkbox])').length, $('#box').matches('div.a.b'), $('p:nth-child(2)').closest('div').id], [4, 2, true, 'list']);
$('#box').insertAdjacentHTML('beforeend', '<b>bold</b>');
same('HTML put beside', [$('#box').innerText, $('#box').lastElementChild.localName, document.body.textContent.endsWith('\u00a9\u00a0')], ['textbold', 'b', true]);
$('#list').lastElementChild.scrollIntoView({ block: 'end' }); await wait(1000);
check('a row scrolled to', Math.abs($('#list').scrollTop - 250) < 2, $('#list').scrollTop);
let clicks = 0; $('#go').addEventListener('click', () => clicks++); $('#go').click();
same('a click by the program', clicks, 1);
$('summary').click(); await wait(100);
same('details open', [$('#d').hasAttribute('open'), $('#d i').offsetHeight > 0], [true, true]);
// Moved by keyframes of the script's own, and done when it says so.
const moved = $('#box').animate([{ width: '100px' }, { width: '300px' }], { duration: 300, fill: 'forwards' });
same('a motion ends', await Promise.race([moved.finished.then(() => 'ended'), wait(3000)]), 'ended');
await wait(100);
same('its keyframes are gone', document.head.querySelectorAll('style').length, 0);
check('where it went', Math.abs($('#box').offsetWidth - 300) < 3, $('#box').offsetWidth);
const held = $('#box').animate({ width: ['100px', '300px'] }, 400); await wait(60); held.pause(); await wait(100); const stood = $('#box').offsetWidth; await wait(500);
check('a motion that waits stands', stood < 290 && Math.abs($('#box').offsetWidth - stood) < 2, [stood, $('#box').offsetWidth]); held.play();
same('goes on to its end', await Promise.race([held.finished.then(() => 'ended'), wait(2000)]), 'ended');
render(html`<progress value=${3} max=${10}></progress>`, $('#list')); await wait(50); const bar = $('#list progress');
same('a bar by Preact', [bar.value, bar.style.getPropertyValue('--full')], [3, '30%']); bar.value = 7; await wait(50); same('and moved', bar.style.getPropertyValue('--full'), '70%');
$('[name=c]').click(); same('a box unticked by a click', $('[name=c]').checked, false); $('#go').click(); same('a button that sends', sent, 3);
same('the page is there', await Promise.race([new Promise((ok) => window.addEventListener('load', () => ok('told'))), wait(1000)]), 'told');
same('and to the document', await Promise.race([new Promise((ok) => document.addEventListener('DOMContentLoaded', () => ok('told'))), wait(1000)]), 'told');
// Words of the window.
window.shared = 5;
same('one global object', [typeof shared, window === globalThis, $('#f') instanceof HTMLElement], ['number', true, true]);
same('small things', [atob(btoa('hi!')), structuredClone({ a: [new Date(5)] }).a[0].getTime(), (1234567.5).toLocaleString(), matchMedia('(min-width: 1px)').matches, matchMedia('(max-width: 1px)').matches], ['hi!', 5, '1,234,567.5', true, false]);
sessionStorage.setItem('k', 1); same('kept while it runs', [sessionStorage.getItem('k'), localStorage.getItem('k')], ['1', null]);
check('nothing is kept on the computer', attempt(() => localStorage.setItem('k', 1) ?? 'kept') === null);
const why = await fetch('https://example.invalid/x').then(() => 'read', (e) => e.message);
check('nor a web address read', why.includes('no web address'), why);
// Pictures of gradients: what is drawn is what a browser draws, as a canvas shows it.
document.body.innerHTML = '<div id="g" style="width: 60px; height: 60px; border-radius: 50%; background: conic-gradient(red 25%, blue 0)"></div><div style="width: 60px; height: 60px; background: radial-gradient(circle at center, lime, black)"></div><dialog id="m">hello</dialog>';
await wait(200);
$('#m').showModal(); await wait(100);
const open = $('#m').offsetHeight; $('#m').close(); await wait(100);
same('a dialog comes and goes', [open > 0, $('#m').offsetHeight], [true, 0]);
document.body.innerHTML = '<p id="w" style="font: italic bold 30px/2 sans-serif; margin: 0">word</p>'; await wait(100);
same('font in one line', [getComputedStyle($('#w')).fontSize, Math.round($('#w').offsetHeight)], ['30px', 60]);
page.hide();
