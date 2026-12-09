/* Geçmiş testi arayüzü dondurmadan arka planda çalıştırır. */
importScripts('engine.js');
self.onmessage = e => {
  const { k1, s, tick } = e.data;
  self.postMessage(self.Engine.backtest(k1, s, tick, 1));
};
