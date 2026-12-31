

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Replacement, Replacement_JsonCodec, Replacement_UEBACodec } from './Replacement.js';
import { ToolCost, ToolCost_JsonCodec, ToolCost_UEBACodec } from './ToolCost.js';
import { ToolDetails, ToolDetails_JsonCodec, ToolDetails_UEBACodec } from './ToolDetails.js';
import { ToolImage, ToolImage_JsonCodec, ToolImage_UEBACodec } from './ToolImage.js';
import { ToolOutput, ToolOutput_JsonCodec, ToolOutput_UEBACodec } from './ToolOutput.js';
import { ToolRequest, ToolRequest_JsonCodec, ToolRequest_UEBACodec } from './ToolRequest.js';
import { ToolResult, ToolResult_JsonCodec, ToolResult_UEBACodec } from './ToolResult.js';
import { ToolUsage, ToolUsage_JsonCodec, ToolUsage_UEBACodec } from './ToolUsage.js';
import { Truncation, Truncation_JsonCodec, Truncation_UEBACodec } from './Truncation.js';
import { TruncationLimit, TruncationLimit_JsonCodec, TruncationLimit_UEBACodec } from './TruncationLimit.js';

class DomainRitesToolsV0_1_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Replacement_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Replacement_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolCost_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolCost_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolDetails_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolDetails_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolImage_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolImage_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolOutput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolOutput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ToolUsage_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ToolUsage_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Truncation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Truncation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TruncationLimit_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TruncationLimit_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainRitesToolsV0_1_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Replacement_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Replacement_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolCost_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolCost_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolDetails_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolDetails_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolImage_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolImage_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolOutput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolOutput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ToolUsage_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ToolUsage_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Truncation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Truncation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TruncationLimit_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TruncationLimit_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainRitesToolsV0_1_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '0.1.0'; }
}

class DomainRitesToolsV0_1_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "rites.tools/:#Replacement": ['0.1.0'],
        "rites.tools/:#ToolCost": ['0.1.0'],
        "rites.tools/:#ToolDetails": ['0.1.0'],
        "rites.tools/:#ToolImage": ['0.1.0'],
        "rites.tools/:#ToolOutput": ['0.1.0'],
        "rites.tools/:#ToolRequest": ['0.1.0'],
        "rites.tools/:#ToolResult": ['0.1.0'],
        "rites.tools/:#ToolUsage": ['0.1.0'],
        "rites.tools/:#Truncation": ['0.1.0'],
        "rites.tools/:#TruncationLimit": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolDetails]#Bash": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolDetails]#Edit": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolDetails]#Find": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolDetails]#Grep": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolDetails]#Ls": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolDetails]#Read": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolOutput]#Bash": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolOutput]#ReadImage": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolOutput]#ReadText": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Bash": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Edit": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Find": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Grep": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Ls": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Read": ['0.1.0'],
        "rites.tools/[rites.tools/:#ToolRequest]#Write": ['0.1.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "rites.tools/:#Replacement": { '0.1.0': 'identical' },
        "rites.tools/:#ToolCost": { '0.1.0': 'identical' },
        "rites.tools/:#ToolDetails": { '0.1.0': 'identical' },
        "rites.tools/:#ToolImage": { '0.1.0': 'identical' },
        "rites.tools/:#ToolOutput": { '0.1.0': 'identical' },
        "rites.tools/:#ToolRequest": { '0.1.0': 'identical' },
        "rites.tools/:#ToolResult": { '0.1.0': 'identical' },
        "rites.tools/:#ToolUsage": { '0.1.0': 'identical' },
        "rites.tools/:#Truncation": { '0.1.0': 'identical' },
        "rites.tools/:#TruncationLimit": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolDetails]#Bash": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolDetails]#Edit": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolDetails]#Find": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolDetails]#Grep": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolDetails]#Ls": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolDetails]#Read": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolOutput]#Bash": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolOutput]#ReadImage": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolOutput]#ReadText": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Bash": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Edit": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Find": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Grep": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Ls": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Read": { '0.1.0': 'identical' },
        "rites.tools/[rites.tools/:#ToolRequest]#Write": { '0.1.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainRitesToolsV0_1_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainRitesToolsV0_1_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainRitesToolsFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('rites.tools', '0.1.0'),
            () => new DomainRitesToolsV0_1_0JsonCodecs(),
            () => new DomainRitesToolsV0_1_0UebaCodecs(),
            () => new DomainRitesToolsV0_1_0Conversions(),
            () => new DomainRitesToolsV0_1_0Meta(),
        );
    }
}