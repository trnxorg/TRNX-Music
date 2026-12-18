// Read only rows rendered for the listener's current request. No private API or session export.
(request => {
    if (location.origin !== 'https://open.spotify.com') return null;
    const one = selector => document.querySelector(selector);
    const search = one('[data-testid=search-input]');
    const path = location.pathname.replace(/^\/intl-[^/]+/, '');
    const next = request.parent;
    const onCollection = next && path === '/' + next.kind + '/' + next.id;
    const bar = one('[data-testid=floating-now-playing-bar]');
    const loggedIn = !!(bar || one('[data-testid=bottom-tab-navigation] a[href="/download"]'));
    if (request.op === 'account') return one('[data-testid=bottom-tab-navigation]') ? {loggedIn} : null;
    // A local favourite is opened by its canonical URL, independent of previous search results.
    if (request.row?.kind === 'track' && request.query === 'spotify:track:' + request.row.id) {
        if (path !== '/track/' + request.row.id || document.readyState !== 'complete') return null;
        if (!loggedIn && one('[data-testid=login-button]')) return {login:true};
        if (!loggedIn) return null;
        // Other play buttons on this page belong to recommendations.
        const play = one('[data-testid=entity-play-button] button[data-testid=play-button]');
        if (!play || play.disabled || play.getAttribute('aria-disabled') === 'true') return null;
        if (!/pause|пауза/i.test(play.getAttribute('aria-label') || '')) play.click();
        return {selected:true};
    }
    // The mobile now-playing sheet is independent of the catalog. Keep it open for the
    // position and transport controls even while browsing. Never wait for a close animation.
    const route = path.match(/^\/search\/(results|song)\/(.+)$/);
    let activeQuery;
    try { activeQuery = route && decodeURIComponent(route[2]); } catch (_) {}
    const songs = route?.[1] === 'song';
    const songsOnly = Number.isInteger(request.songOffset);
    const tab = one('[data-testid=bottom-tab-navigation] a[href="/search"]');
    if (songs && (!songsOnly || activeQuery !== request.query)) {
        tab?.click();
        return null;
    }
    const isResult = activeQuery === request.query && search && search.value === request.query;
    if (!onCollection && !isResult) {
        if (search) {
            if (search.value !== request.query) {
                Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(search,request.query);
                search.dispatchEvent(new Event('input',{bubbles:true}));
            }
        } else if (one('button[data-testid=search]')) one('button[data-testid=search]').click();
        else if (!path.startsWith('/search')) tab?.click();
        return null;
    }
    if (songsOnly && !songs) {
        const chips = document.querySelectorAll('[data-testid=filter-chips-container] button');
        const tracks = Array.from(chips).find(b => /^(треки|песни|tracks|songs)$/i.test(b.innerText.trim()));
        if (tracks) tracks.click();
        else if (chips.length) return {loggedIn,rows:[]};
        return null;
    }

    const types = {
        'трек':'track',track:'track',song:'track','песня':'track',
        'исполнитель':'artist',artist:'artist','артист':'artist',
        'альбом':'album',album:'album',ep:'album','мини-альбом':'album',
        'сингл':'album',single:'album','плейлист':'playlist',playlist:'playlist'
    };
    const rows = [];
    const desired = onCollection ? request.row : next || request.row;
    const area = onCollection ? document : one('[data-testid=search-page]');
    if (!area) return null;
    const list = area.querySelectorAll('[data-encore-id=listRow]');
    const offset = songs ? request.songOffset : 0;
    if (songs && !navigator.onLine) return {offline:true};
    // Scrolling into the sentinel grows the existing mobile list. A visit to an album
    // can reset it, so restore the requested depth when selecting an older result.
    if (songs && list.length && list.length <= offset) {
        list[list.length - 1].scrollIntoView({block:'end', behavior:'instant'});
        if (list.length < offset || desired || area.querySelector('[role=progressbar]')) return null;
        return {loggedIn,rows:[]};
    }
    for (let index = desired ? 0 : offset; index < list.length; index++) {
        const e = list[index];
        const label = e.getAttribute('aria-labelledby') || '';
        const id = label.match(/([A-Za-z0-9]{22})(?:-\d+)?$/)?.[1];
        const title = e.querySelector('[data-encore-id=listRowTitle]')?.textContent?.trim();
        if (!id || !title) continue;
        const info = e.querySelector('[data-encore-id=listRowDetails]')?.innerText ||
            e.querySelector('[data-encore-id=text]')?.innerText || '';
        const parts = info.split(/\s*[•·]\s*/);
        const kind = onCollection
            ? (e.dataset.testid === 'track-row' || e.querySelector('a[href^="/track/"]') ||
               label.includes('spotify:track:') ? 'track' : null)
            : types[parts[0].toLowerCase()];
        if (!kind) continue;
        if (desired && desired.kind === kind && desired.id === id) {
            if (kind === 'track' && !loggedIn && one('[data-testid=login-button]')) return {login:true};
            const hit = e.querySelector('[data-testid=mouse-only-link]') || e;
            hit.click();
            return kind === 'track' ? {selected:true} : null;
        }
        const img = e.querySelector('img')?.src || (onCollection && next.image) || '';
        const subtitle = (onCollection ? (next.kind === 'artist' ? next.title : info) : parts.slice(1).join(' · '))
            .replace(/\s+\|\s+/g, ', ');
        rows.push({kind,id,title,subtitle,image:img,songIndex:songs ? index : undefined});
    }
    if (desired || !rows.length && one('[role=progressbar]')) return null;
    const nextTrackOffset = songs ? list.length :
        !next && rows.some(r => r.kind === 'track') ? 0 : undefined;
    return {loggedIn,rows,nextTrackOffset};
})
