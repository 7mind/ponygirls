import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Operation, Operation_JsonCodec} from './Operation.js'

export class ArchiveHelpOffer implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _operation: Operation;
    private readonly _wantArchiveReader: boolean;

    constructor(requestId: string, operation: Operation, wantArchiveReader: boolean) {
        this._requestId = requestId
        this._operation = operation
        this._wantArchiveReader = wantArchiveReader
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get operation(): Operation {
        return this._operation;
    }
    public get wantArchiveReader(): boolean {
        return this._wantArchiveReader;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            operation: this._operation,
            wantArchiveReader: this._wantArchiveReader
        };
    }

    public with(overrides: {requestId?: string; operation?: Operation; wantArchiveReader?: boolean}): ArchiveHelpOffer {
        return new ArchiveHelpOffer(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'operation' in overrides ? overrides.operation! : this._operation,
            'wantArchiveReader' in overrides ? overrides.wantArchiveReader! : this._wantArchiveReader
        );
    }

    public static fromPlain(obj: {requestId: string; operation: Operation; wantArchiveReader: boolean}): ArchiveHelpOffer {
        return new ArchiveHelpOffer(
            obj.requestId,
            obj.operation,
            obj.wantArchiveReader
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveHelpOffer.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveHelpOffer.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveHelpOffer'
    public baboonTypeIdentifier() {
        return ArchiveHelpOffer.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveHelpOffer.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveHelpOffer.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveHelpOffer.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveHelpOffer_JsonCodec {
        return ArchiveHelpOffer_JsonCodec.instance
    }
}

export class ArchiveHelpOffer_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveHelpOffer): unknown {
        if (this !== ArchiveHelpOffer_JsonCodec.lazyInstance.value) {
          return ArchiveHelpOffer_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "operation": Operation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.operation),
            "wantArchiveReader": value.wantArchiveReader,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveHelpOffer {
        if (this !== ArchiveHelpOffer_JsonCodec .lazyInstance.value) {
            return ArchiveHelpOffer_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveHelpOffer (
            obj["requestId"] as string,
            Operation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["operation"]),
            obj["wantArchiveReader"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveHelpOffer_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveHelpOffer_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveHelpOffer'
    public baboonTypeIdentifier() {
        return ArchiveHelpOffer_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveHelpOffer_JsonCodec())
    public static get instance(): ArchiveHelpOffer_JsonCodec {
        return ArchiveHelpOffer_JsonCodec.lazyInstance.value
    }
}