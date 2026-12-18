// Use the site's enabled controls. The site remains in charge of ads and Free limits.
((action, ms) => {
    if (location.origin !== 'https://open.spotify.com') return null;
    const find = id => document.querySelector('[data-testid="' + id + '"]');
    const allowed = b => b && !b.disabled && b.getAttribute('aria-disabled') !== 'true';
    const bar = find('floating-now-playing-bar');
    const np = find('npv-container');
    const progress = bar?.querySelector('[style*="--animationPlayState"]');
    const css = name => progress?.style.getPropertyValue('--' + name).trim();
    const slider = np?.querySelector('[data-testid=npv-progress-bar-wrapper] input[type=range]');
    const toggle = find('npv-play-button') || bar?.querySelector('[data-test-id=play-pause-button]') ||
        find('control-button-playpause');
    const next = find('npv-skip-forward-button') || find('control-button-skip-forward');
    const prev = find('npv-skip-previous-button') || find('control-button-skip-back');
    const s = navigator.mediaSession;
    const m = s && s.metadata;
    const media = Array.from(document.querySelectorAll('audio,video')).find(e => !e.paused);
    const playing = progress ? css('animationPlayState') === 'running'
        : s && s.playbackState !== 'none' ? s.playbackState === 'playing'
        : !!media || /pause|пауза/i.test(toggle && toggle.getAttribute('aria-label') || '');
    const buttons = {NEXT:next, PREVIOUS:prev, [playing ? 'PAUSE' : 'PLAY']:toggle};
    if (action) {
        if (action === 'EXPAND') {
            if (!np && bar) bar.click();
            return !!bar;
        }
        if (action === 'SEEK' && allowed(slider)) {
            Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(slider,String(ms/1000));
            slider.dispatchEvent(new Event('input',{bubbles:true}));
            slider.dispatchEvent(new Event('change',{bubbles:true}));
            return true;
        }
        if (!allowed(buttons[action])) return false;
        buttons[action].click();
        return true;
    }
    const actions = Object.keys(buttons).filter(key => allowed(buttons[key]));
    if (allowed(slider)) actions.push('SEEK');
    // The collapsed carousel also contains the previous and upcoming songs.
    // Prefer the expanded player's title, artist and URI as one unit.
    const meta = find('npv-metadata-container');
    const track = meta?.querySelector('a[href*="/track/"]');
    const id = track?.pathname.match(/\/track\/([A-Za-z0-9]{22})\/?$/)?.[1];
    const labels = (meta?.innerText || '').split('\n').map(s => s.trim()).filter(Boolean);
    const fallback = (bar?.innerText || '').split('\n').filter(Boolean);
    const title = track?.textContent?.trim() || labels[0] || m?.title || fallback[0] || '';
    const artist = labels[1] || m?.artist || (title === fallback[0] ? fallback[1] : '') || '';
    const position = slider ? +slider.value * 1000 : Math.abs(parseFloat(css('animationDelay'))) || 0;
    const duration = slider ? +slider.max * 1000 : parseFloat(css('finalAnimationDuration')) || 0;
    return {title, artist, uri: id ? 'spotify:track:' + id : '',
        cover:bar?.querySelector('img')?.src || '', playing, actions, position, duration, expanded:!!np};
})
