"use strict";
const worker = new Worker("worker.mjs", {type:"module"});
worker.onmessage = ({data}) => fetch("result", {method:"POST", body:JSON.stringify(data)});
worker.onerror = event => fetch("result", {method:"POST", body:JSON.stringify({error:event.message || "Échec du moteur Python"})});
fetch("job").then(r => r.json()).then(job => worker.postMessage(job));
