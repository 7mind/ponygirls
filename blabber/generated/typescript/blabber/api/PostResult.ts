import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RecipientOutlook, RecipientOutlook_JsonCodec, RecipientOutlook_UEBACodec} from './RecipientOutlook.js'

export class PostResult implements BaboonGeneratedLatest {
    private readonly _seq: number;
    private readonly _createdAt: string;
    private readonly _recipients: Array<RecipientOutlook>;
    private readonly _replayed: boolean;

    constructor(seq: number, createdAt: string, recipients: Array<RecipientOutlook>, replayed: boolean) {
        this._seq = seq
        this._createdAt = createdAt
        this._recipients = recipients
        this._replayed = replayed
    }

    public get seq(): number {
        return this._seq;
    }
    public get createdAt(): string {
        return this._createdAt;
    }
    public get recipients(): Array<RecipientOutlook> {
        return this._recipients;
    }
    public get replayed(): boolean {
        return this._replayed;
    }

    public toJSON(): Record<string, unknown> {
        return {
            seq: this._seq,
            createdAt: this._createdAt,
            recipients: this._recipients,
            replayed: this._replayed
        };
    }

    public with(overrides: {seq?: number; createdAt?: string; recipients?: Array<RecipientOutlook>; replayed?: boolean}): PostResult {
        return new PostResult(
            'seq' in overrides ? overrides.seq! : this._seq,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'recipients' in overrides ? overrides.recipients! : this._recipients,
            'replayed' in overrides ? overrides.replayed! : this._replayed
        );
    }

    public static fromPlain(obj: {seq: number; createdAt: string; recipients: Array<RecipientOutlook>; replayed: boolean}): PostResult {
        return new PostResult(
            obj.seq,
            obj.createdAt,
            obj.recipients,
            obj.replayed
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PostResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PostResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PostResult'
    public baboonTypeIdentifier() {
        return PostResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return PostResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return PostResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return PostResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): PostResult_JsonCodec {
        return PostResult_JsonCodec.instance
    }
    public static binCodec(): PostResult_UEBACodec {
        return PostResult_UEBACodec.instance
    }
}

export class PostResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PostResult): unknown {
        if (this !== PostResult_JsonCodec.lazyInstance.value) {
          return PostResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "seq": value.seq,
            "createdAt": value.createdAt,
            "recipients": Array.from(value.recipients).map(item => RecipientOutlook_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "replayed": value.replayed,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PostResult {
        if (this !== PostResult_JsonCodec .lazyInstance.value) {
            return PostResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PostResult (
            BaboonJsonDecode.i32(obj["seq"]),
            obj["createdAt"] as string,
            (obj["recipients"] as unknown[]).map(item => RecipientOutlook_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["replayed"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PostResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PostResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PostResult'
    public baboonTypeIdentifier() {
        return PostResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PostResult_JsonCodec())
    public static get instance(): PostResult_JsonCodec {
        return PostResult_JsonCodec.lazyInstance.value
    }
}

export class PostResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PostResult, writer: BaboonBinWriter): void {
        if (this !== PostResult_UEBACodec.lazyInstance.value) {
            PostResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.seq);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.createdAt);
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
                BinTools.writeI32(buffer, Array.from(value.recipients).length);
            for (const item of value.recipients) {
                RecipientOutlook_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, value.seq);
            BinTools.writeString(writer, value.createdAt);
            BinTools.writeI32(writer, Array.from(value.recipients).length);
            for (const item of value.recipients) {
                RecipientOutlook_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeBool(writer, value.replayed);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PostResult {
        if (this !== PostResult_UEBACodec .lazyInstance.value) {
            return PostResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const seq = BinTools.readI32(reader);
        const createdAt = BinTools.readString(reader);
        const recipients = Array.from({ length: BinTools.readCount(reader) }, () => RecipientOutlook_UEBACodec.instance.decode(ctx, reader));
        const replayed = BinTools.readBool(reader);
        return new PostResult(
            seq,
            createdAt,
            recipients,
            replayed,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PostResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PostResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PostResult'
    public baboonTypeIdentifier() {
        return PostResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PostResult_UEBACodec())
    public static get instance(): PostResult_UEBACodec {
        return PostResult_UEBACodec.lazyInstance.value
    }
}