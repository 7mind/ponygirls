import { join } from "node:path";
import { type ChildContextContributor } from "../../../child-context/contract.ts";

export function buildLabel(startup: boolean, access: boolean) {
  const name = "BUILD_LABEL";
  const contributor: ChildContextContributor = {
    id: "build-label",
    plan(spawn) {
      if (!startup && !access) return undefined;
      return {
        availableFiles: spawn.availableFiles, selection: spawn.selection,
        workspace: startup ? directories => directories.map(directory => ({ directory, names: [name], required: false })) : null,
        prepare(selected, result) {
          if ("error" in result) throw result.error;
          return { files: [...selected, ...result.files], data: "label", verifyInstallation: true };
        },
        validate() {},
      };
    },
    observes: input => access && input.tool === "read",
    onAccess(input, directory) {
      const label = join(directory.path, name);
      if (!access || input.tool !== "read" || input.files.some(f => f.path === label) || input.accepted.some(f => f.key === label)) return undefined;
      return {
        workspace: () => [{ directory: directory.path, names: [name], required: false }],
        finish(files) {
          if (!files.length) return undefined;
          let prefix = "";
          const fragments = files.map(file => {
            const offset = prefix.length, text = `Build: ${file.content}`;
            prefix += text + "\n";
            return { key: file.path, text, offset, replay: "tool-result-only" as const };
          });
          return { fragments, prefix };
        },
        failure: () => "Build label unavailable\n",
      };
    },
  };
  return () => contributor;
}
