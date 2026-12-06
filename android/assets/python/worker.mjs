import {loadPyodide} from "./pyodide.mjs";
const here = new URL("./", self.location.href).href;
self.partageRequest = function(payload) {
    const req = new XMLHttpRequest();
    req.open("POST", here + "network", false);
    req.send(payload);
    if (req.status !== 200) throw new Error("Accès réseau refusé (" + req.status + ")");
    return req.responseText;
};
self.onmessage = async ({data}) => {
    try {
        const py = await loadPyodide({indexURL: here});
        const [runner, extras] = await Promise.all([
            fetch(here+"runner.py").then(r=>r.text()),
            fetch(here+"modules.zip").then(r=>r.arrayBuffer())
        ]);
        py.unpackArchive(extras, "zip", {extractDir:"/vendor"});
        py.globals.set("_job_json", JSON.stringify(data));
        self.postMessage(JSON.parse(await py.runPythonAsync(runner)));
    } catch (e) {
        self.postMessage({error:String(e.message || e).split("\n").filter(x=>x.trim()).slice(-2).join(" ").slice(0,350)});
    }
};
