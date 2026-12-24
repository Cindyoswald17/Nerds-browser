// Kirim pesan ke engine C++ lewat Native Messaging GeckoView.
// Nama aplikasi native "nerds_core" harus sama dengan yang didaftarkan
// di MainActivity.setMessageDelegate(..., "nerds_core").
browser.runtime.sendNativeMessage("nerds_core", { event: "boot", from: "extension" })
  .then((response) => console.log("Balasan dari C++:", response))
  .catch((err) => console.error("Error bridge:", err));
