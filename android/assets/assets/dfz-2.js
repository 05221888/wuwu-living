/* 大肥猪 · 设计系统 2.0 的页面小助手（放在 <head> 里，越早越好）
   1) 皮肤跟随客厅设置：localStorage.ww-theme -> <html data-theme>
   2) 滚动后给 <html> 加 .is-scrolled，顶栏据此出分隔线和投影 */
(function(){
  var d = document.documentElement;
  try {
    var k = localStorage.getItem('ww-theme') || 'bento';
    if (k !== 'bento' && k !== 'classic' && k !== 'aurora') k = 'bento';
    d.setAttribute('data-theme', k);
  } catch (e) { d.setAttribute('data-theme', 'bento'); }
  function tick(){ d.classList.toggle('is-scrolled', (window.pageYOffset || d.scrollTop || 0) > 6); }
  window.addEventListener('scroll', tick, { passive: true });
  window.addEventListener('load', tick);
  tick();

  // 放映室：短剧流有「新版卡片」和「老版全屏」两套，右栏/标题只对老版有意义
  if (d.getAttribute('data-room') === 'vod') {
    var sync = function () {
      var st = document.getElementById('sfStage');
      if (st) d.classList.toggle('sf-home', !!st.querySelector('.home-card'));
    };
    var boot = function () {
      var st = document.getElementById('sfStage');
      if (!st) return;
      try { new MutationObserver(sync).observe(st, { childList: true }); } catch (e) {}
      sync();
    };
    if (document.body) boot(); else document.addEventListener('DOMContentLoaded', boot);
  }
})();
