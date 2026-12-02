/* 大肥猪 · 房间切换入口
   六间本地房 + 书房都有各自的 .top。这里只在它旁边补一个「十四间房」，
   点回首页并自动打开房间菜单；不改页面自己的结构，也不碰返回按钮。
   嵌入态（舞台 iframe）由页面 CSS 隐藏 .top，这个入口自然不出现。 */
(function () {
  'use strict';
  var top = document.querySelector('header.top, .top');
  if (!top) return;

  var host = top.querySelector('.top-act');
  if (!host) {
    host = document.createElement('div');
    host.className = 'top-act';
    top.appendChild(host);
  }
  if (host.querySelector('[data-ww-rooms]')) return;

  var a = document.createElement('a');
  a.className = 'rooms-nav';
  a.href = '/?rooms=1';
  a.setAttribute('data-ww-rooms', '1');
  a.setAttribute('aria-label', '打开标签菜单');
  a.title = '全部标签';
  a.innerHTML =
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" aria-hidden="true">' +
    '<rect x="4" y="4" width="6" height="6" rx="1.5"/><rect x="14" y="4" width="6" height="6" rx="1.5"/>' +
    '<rect x="4" y="14" width="6" height="6" rx="1.5"/><rect x="14" y="14" width="6" height="6" rx="1.5"/>' +
    '</svg><span>标签</span>';

  // 放在最前面：返回客厅仍是第一入口，房间菜单是紧挨着的第二个
  host.insertBefore(a, host.firstChild);
})();
