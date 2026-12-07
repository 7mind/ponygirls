import { type ChildContextContributor } from "../../../child-context/contract.ts";

export function buildLabel(startup: boolean, access: boolean) {
  const ancestorNames = ["BUILD_LABEL"];
  const contributor: ChildContextContributor = {
    id: "build-label",
    plan(spawn) {
      if (!startup && !access) return undefined;
      return {
        availableFiles: spawn.availableFiles, selection: spawn.selection,
        workspace: startup ? { ancestorNames, relativeFiles: [], knownPaths: [] } : null,
        prepare(selected, result) {
          if ("error" in result) throw result.error;
          return { files: [...selected, ...result.files], data: "label", verifyInstallation: true };
        },
        validate() {},
      };
    },
    observes: input => access && input.tool === "read",
    onAccess(input) {
      if (!access || input.tool !== "read") return undefined;
      return {
        ancestorNames, knownPaths: [...input.files.map(file => file.path), ...input.accepted.map(fragment => fragment.key)],
        finish(files) {
          if (!files.length) return undefined;
          const fragments = files.map(file => ({ key: file.path, text: `Build: ${file.content}` }));
          return { fragments, prefix: fragments.map(fragment => fragment.text + "\n").join("") };
        },
        failure: () => "Build label unavailable\n",
      };
    },
  };
  return () => contributor;
}
