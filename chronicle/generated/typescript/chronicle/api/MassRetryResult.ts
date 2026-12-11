import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {MassRetryCounts, MassRetryCounts_JsonCodec} from './MassRetryCounts.js'

export class MassRetryResult implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _targetProfile: string;
    private readonly _counts: MassRetryCounts;

    constructor(requestId: string, targetProfile: string, counts: MassRetryCounts) {
        this._requestId = requestId
        this._targetProfile = targetProfile
        this._counts = counts
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get counts(): MassRetryCounts {
        return this._counts;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            targetProfile: this._targetProfile,
            counts: this._counts
        };
    }

    public with(overrides: {requestId?: string; targetProfile?: string; counts?: MassRetryCounts}): MassRetryResult {
        return new MassRetryResult(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'counts' in overrides ? overrides.counts! : this._counts
        );
    }

    public static fromPlain(obj: {requestId: string; targetProfile: string; counts: MassRetryCounts}): MassRetryResult {
        return new MassRetryResult(
            obj.requestId,
            obj.targetProfile,
            obj.counts
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryResult'
    public baboonTypeIdentifier() {
        return MassRetryResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MassRetryResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MassRetryResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MassRetryResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): MassRetryResult_JsonCodec {
        return MassRetryResult_JsonCodec.instance
    }
}

export class MassRetryResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MassRetryResult): unknown {
        if (this !== MassRetryResult_JsonCodec.lazyInstance.value) {
          return MassRetryResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "targetProfile": value.targetProfile,
            "counts": MassRetryCounts_JsonCodec.instance.encode(BaboonCodecContext.Default, value.counts),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MassRetryResult {
        if (this !== MassRetryResult_JsonCodec .lazyInstance.value) {
            return MassRetryResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MassRetryResult (
            obj["requestId"] as string,
            obj["targetProfile"] as string,
            MassRetryCounts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["counts"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MassRetryResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MassRetryResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MassRetryResult'
    public baboonTypeIdentifier() {
        return MassRetryResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MassRetryResult_JsonCodec())
    public static get instance(): MassRetryResult_JsonCodec {
        return MassRetryResult_JsonCodec.lazyInstance.value
    }
}