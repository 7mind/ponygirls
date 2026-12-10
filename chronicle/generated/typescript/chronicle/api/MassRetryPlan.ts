import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {MassRetryCounts, MassRetryCounts_JsonCodec} from './MassRetryCounts.js'

export class MassRetryPlan implements BaboonGeneratedLatest {
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _counts: MassRetryCounts;

    constructor(targetProfile: string, selectionHash: string, counts: MassRetryCounts) {
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._counts = counts
    }

    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get counts(): MassRetryCounts {
        return this._counts;
    }

    public toJSON(): Record<string, unknown> {
        return {
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            counts: this._counts
        };
    }

    public with(overrides: {targetProfile?: string; selectionHash?: string; counts?: MassRetryCounts}): MassRetryPlan {
        return new MassRetryPlan(
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'counts' in overrides ? overrides.counts! : this._counts
        );
    }

    public static fromPlain(obj: {targetProfile: string; selectionHash: string; counts: MassRetryCounts}): MassRetryPlan {
        return new MassRetryPlan(
            obj.targetProfile,
            obj.selectionHash,
            obj.counts
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryPlan.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryPlan.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryPlan'
    public baboonTypeIdentifier() {
        return MassRetryPlan.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MassRetryPlan.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MassRetryPlan.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MassRetryPlan.BaboonMinReaderVersions
    }
    public static jsonCodec(): MassRetryPlan_JsonCodec {
        return MassRetryPlan_JsonCodec.instance
    }
}

export class MassRetryPlan_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MassRetryPlan): unknown {
        if (this !== MassRetryPlan_JsonCodec.lazyInstance.value) {
          return MassRetryPlan_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "counts": MassRetryCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.counts),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MassRetryPlan {
        if (this !== MassRetryPlan_JsonCodec .lazyInstance.value) {
            return MassRetryPlan_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MassRetryPlan (
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            MassRetryCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["counts"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryPlan_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryPlan_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryPlan'
    public baboonTypeIdentifier() {
        return MassRetryPlan_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MassRetryPlan_JsonCodec())
    public static get instance(): MassRetryPlan_JsonCodec {
        return MassRetryPlan_JsonCodec.lazyInstance.value
    }
}