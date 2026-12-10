'use strict';
window.YT = {Player: function (id, options) {
  const frame = document.getElementById(id);
  const embedOrigin = 'https://www.youtube-nocookie.com';
  const selectedVideo = 'https://www.youtube.com/watch?v=M7lc1UVf-VE';
  let state = -1;
  let currentTime = 0;
  let duration = 0;
  const command = (type, position) => frame.contentWindow.postMessage({type, position}, embedOrigin);
  const player = {
    getPlayerState: () => state,
    getVideoUrl: () => selectedVideo,
    getCurrentTime: () => currentTime,
    getDuration: () => duration,
    playVideo: () => command('play'),
    pauseVideo: () => command('pause'),
    cueVideoById: ({startSeconds}) => command('seek', startSeconds),
  };
  window.addEventListener('message', (event) => {
    if (event.origin !== embedOrigin || event.source !== frame.contentWindow) return;
    const sample = event.data;
    if (!sample || typeof sample !== 'object') return;
    if (sample.type === 'error') return options.events.onError({data: 5});
    currentTime = sample.currentTime;
    duration = sample.duration;
    if (sample.type === 'ready') options.events.onReady({target: player});
    if (state !== sample.state) {
      state = sample.state;
      options.events.onStateChange({data: state});
    }
  });
  return player;
}};
window.onYouTubeIframeAPIReady();
