import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class MutationReceipt implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _operation: string;
    private readonly _entityId: string | undefined;

    constructor(requestId: string, operation: string, entityId: string | undefined) {
        this._requestId = requestId
        this._operation = operation
        this._entityId = entityId
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get operation(): string {
        return this._operation;
    }
    public get entityId(): string | undefined {
        return this._entityId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            operation: this._operation,
            entityId: this._entityId !== undefined ? this._entityId : undefined
        };
    }

    public with(overrides: {requestId?: string; operation?: string; entityId?: string | undefined}): MutationReceipt {
        return new MutationReceipt(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'operation' in overrides ? overrides.operation! : this._operation,
            'entityId' in overrides ? overrides.entityId! : this._entityId
        );
    }

    public static fromPlain(obj: {requestId: string; operation: string; entityId: string | undefined}): MutationReceipt {
        return new MutationReceipt(
            obj.requestId,
            obj.operation,
            obj.entityId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MutationReceipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MutationReceipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MutationReceipt'
    public baboonTypeIdentifier() {
        return MutationReceipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MutationReceipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MutationReceipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MutationReceipt.BaboonMinReaderVersions
    }
    public static jsonCodec(): MutationReceipt_JsonCodec {
        return MutationReceipt_JsonCodec.instance
    }
    public static binCodec(): MutationReceipt_UEBACodec {
        return MutationReceipt_UEBACodec.instance
    }
}

export class MutationReceipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MutationReceipt): unknown {
        if (this !== MutationReceipt_JsonCodec.lazyInstance.value) {
          return MutationReceipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "operation": value.operation,
            "entityId": value.entityId === undefined ? null : value.entityId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MutationReceipt {
        if (this !== MutationReceipt_JsonCodec .lazyInstance.value) {
            return MutationReceipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MutationReceipt (
            obj["requestId"] as string,
            obj["operation"] as string,
            obj["entityId"] === undefined || obj["entityId"] === null ? undefined : obj["entityId"] === undefined || obj["entityId"] === null ? undefined : obj["entityId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MutationReceipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MutationReceipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MutationReceipt'
    public baboonTypeIdentifier() {
        return MutationReceipt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MutationReceipt_JsonCodec())
    public static get instance(): MutationReceipt_JsonCodec {
        return MutationReceipt_JsonCodec.lazyInstance.value
    }
}

export class MutationReceipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MutationReceipt, writer: BaboonBinWriter): void {
        if (this !== MutationReceipt_UEBACodec.lazyInstance.value) {
            MutationReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.operation);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.entityId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeUuid(buffer, value.entityId);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([17, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.operation);
            if (value.entityId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeUuid(writer, value.entityId);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MutationReceipt {
        if (this !== MutationReceipt_UEBACodec .lazyInstance.value) {
            return MutationReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const operation = BinTools.readString(reader);
        const entityId = (!BinTools.readBool(reader) ? undefined : BinTools.readUuid(reader));
        return new MutationReceipt(
            requestId,
            operation,
            entityId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MutationReceipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MutationReceipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MutationReceipt'
    public baboonTypeIdentifier() {
        return MutationReceipt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MutationReceipt_UEBACodec())
    public static get instance(): MutationReceipt_UEBACodec {
        return MutationReceipt_UEBACodec.lazyInstance.value
    }
}