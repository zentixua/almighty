// A canvas keeps the name of its font, however long.
// Ends: font holds at most
page.hud();
const c = document.createElement('canvas');
document.body.append(c);
c.getContext('2d').font = 'x'.repeat(200000);
