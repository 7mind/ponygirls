import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {AliasRef, AliasRef_JsonCodec, AliasRef_UEBACodec} from './AliasRef.js'

export class ApplyResult implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _requestId: string;
    private readonly _generation: bigint;
    private readonly _created: Array<AliasRef>;
    private readonly _replayed: boolean;

    constructor(scope: string, requestId: string, generation: bigint, created: Array<AliasRef>, replayed: boolean) {
        this._scope = scope
        this._requestId = requestId
        this._generation = generation
        this._created = created
        this._replayed = replayed
    }

    public get scope(): string {
        return this._scope;
    }
    public get requestId(): string {
        return this._requestId;
    }
    public get generation(): bigint {
        return this._generation;
    }
    public get created(): Array<AliasRef> {
        return this._created;
    }
    public get replayed(): boolean {
        return this._replayed;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            requestId: this._requestId,
            generation: this._generation,
            created: this._created,
            replayed: this._replayed
        };
    }

    public with(overrides: {scope?: string; requestId?: string; generation?: bigint; created?: Array<AliasRef>; replayed?: boolean}): ApplyResult {
        return new ApplyResult(
            'scope' in overrides ? overrides.scope! : this._scope,
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'generation' in overrides ? overrides.generation! : this._generation,
            'created' in overrides ? overrides.created! : this._created,
            'replayed' in overrides ? overrides.replayed! : this._replayed
        );
    }

    public static fromPlain(obj: {scope: string; requestId: string; generation: bigint; created: Array<AliasRef>; replayed: boolean}): ApplyResult {
        return new ApplyResult(
            obj.scope,
            obj.requestId,
            obj.generation,
            obj.created,
            obj.replayed
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplyResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplyResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplyResult'
    public baboonTypeIdentifier() {
        return ApplyResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ApplyResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ApplyResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ApplyResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ApplyResult_JsonCodec {
        return ApplyResult_JsonCodec.instance
    }
    public static binCodec(): ApplyResult_UEBACodec {
        return ApplyResult_UEBACodec.instance
    }
}

export class ApplyResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ApplyResult): unknown {
        if (this !== ApplyResult_JsonCodec.lazyInstance.value) {
          return ApplyResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "requestId": value.requestId,
            "generation": value.generation.toString(),
            "created": Array.from(value.created).map(item => AliasRef_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "replayed": value.replayed,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ApplyResult {
        if (this !== ApplyResult_JsonCodec .lazyInstance.value) {
            return ApplyResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ApplyResult (
            obj["scope"] as string,
            obj["requestId"] as string,
            BaboonJsonDecode.i64(obj["generation"]),
            (obj["created"] as unknown[]).map(item => AliasRef_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["replayed"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplyResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplyResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplyResult'
    public baboonTypeIdentifier() {
        return ApplyResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplyResult_JsonCodec())
    public static get instance(): ApplyResult_JsonCodec {
        return ApplyResult_JsonCodec.lazyInstance.value
    }
}

export class ApplyResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ApplyResult, writer: BaboonBinWriter): void {
        if (this !== ApplyResult_UEBACodec.lazyInstance.value) {
            ApplyResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.generation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.created).length);
            for (const item of value.created) {
                AliasRef_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.replayed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.scope);
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeI64(writer, value.generation);
            BinTools.writeI32(writer, Array.from(value.created).length);
            for (const item of value.created) {
                AliasRef_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeBool(writer, value.replayed);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ApplyResult {
        if (this !== ApplyResult_UEBACodec .lazyInstance.value) {
            return ApplyResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const requestId = BinTools.readUuid(reader);
        const generation = BinTools.readI64(reader);
        const created = Array.from({ length: BinTools.readCount(reader) }, () => AliasRef_UEBACodec.instance.decode(ctx, reader));
        const replayed = BinTools.readBool(reader);
        return new ApplyResult(
            scope,
            requestId,
            generation,
            created,
            replayed,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplyResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplyResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplyResult'
    public baboonTypeIdentifier() {
        return ApplyResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplyResult_UEBACodec())
    public static get instance(): ApplyResult_UEBACodec {
        return ApplyResult_UEBACodec.lazyInstance.value
    }
}