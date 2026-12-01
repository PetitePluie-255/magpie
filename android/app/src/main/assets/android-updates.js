// Keep the core's version row and pill; only adapt Android's version and
// remove desktop-only updater controls and their desktop signature claims.
((version) => {
  if (!document.getElementById('android-update-style')) {
    const style = document.createElement('style');
    style.id = 'android-update-style';
    style.textContent = '.update-auto-row,.update-every-row,.update-channel-row,.update-download-row,.update-restart-row,.update-mirror-row,#updateSourceRow{display:none!important}.android-version-row>.val{flex-wrap:wrap;max-width:100%}.android-version-row>.val>code{flex:0 0 100%;white-space:normal;overflow:visible;max-width:100%;text-align:right}';
    document.head.append(style);
  }
  if (!window.androidUpdateRow && typeof renderUpdate === 'function') {
    window.androidUpdateRow = renderUpdate;
    renderUpdate = async function (row, status) {
      row.classList.add('android-version-row');
      await window.androidUpdateRow(row, status);
      const code = row.querySelector('.val > code');
      if (code) code.textContent = version;
    };
  }
  if (!window.androidUpdateSkip && typeof skipUpdate === 'function') {
    window.androidUpdateSkip = skipUpdate;
    skipUpdate = async function (version) {
      await fetch('/api/update/quiet?hidden=' + (version ? '1' : '0'), {method: 'POST'});
      return window.androidUpdateSkip(version);
    };
  }
  if (typeof renderUpdateBadge === 'function') renderUpdateBadge();
})(ANDROID_VERSION);
