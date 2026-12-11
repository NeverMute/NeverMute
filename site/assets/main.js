(() => {
  'use strict';

  const languages = document.querySelector('.language-menu');
  if (languages) {
    const summary = languages.querySelector('summary');
    languages.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && languages.open) {
        languages.open = false;
        summary.focus();
        event.stopPropagation();
      }
    });
    document.addEventListener('pointerdown', (event) => {
      if (languages.open && !languages.contains(event.target)) languages.open = false;
    });
    document.addEventListener('focusin', (event) => {
      if (languages.open && !languages.contains(event.target)) languages.open = false;
    });
  }

  const guide = document.getElementById('install');
  if (!guide) return;
  if (window.location.hash === '#install') guide.open = true;
  document.querySelectorAll('a[href="#install"]').forEach((link) => {
    link.addEventListener('click', () => {
      guide.open = true;
      requestAnimationFrame(() => {
        const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
        guide.scrollIntoView({ behavior: reduced ? 'auto' : 'smooth', block: 'start' });
        guide.querySelector('summary').focus({ preventScroll: true });
      });
    });
  });
})();
