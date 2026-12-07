export interface InventoryRow {
  agentId: string;
  parentId: string | null;
  label: string;
  state: string;
  paths: string[];
  complete: boolean;
}

export interface PaneInventory {
  mainPaths: string[];
  subagents: InventoryRow[] | undefined;
}
