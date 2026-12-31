import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {UserInfo, UserInfo_JsonCodec, UserInfo_UEBACodec} from './UserInfo.js'

export class UsersResult implements BaboonGeneratedLatest {
    private readonly _items: Array<UserInfo>;

    constructor(items: Array<UserInfo>) {
        this._items = items
    }

    public get items(): Array<UserInfo> {
        return this._items;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items
        };
    }

    public with(overrides: {items?: Array<UserInfo>}): UsersResult {
        return new UsersResult(
            'items' in overrides ? overrides.items! : this._items
        );
    }

    public static fromPlain(obj: {items: Array<UserInfo>}): UsersResult {
        return new UsersResult(
            obj.items
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return UsersResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return UsersResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#UsersResult'
    public baboonTypeIdentifier() {
        return UsersResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return UsersResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return UsersResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return UsersResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): UsersResult_JsonCodec {
        return UsersResult_JsonCodec.instance
    }
    public static binCodec(): UsersResult_UEBACodec {
        return UsersResult_UEBACodec.instance
    }
}

export class UsersResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UsersResult): unknown {
        if (this !== UsersResult_JsonCodec.lazyInstance.value) {
          return UsersResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => UserInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UsersResult {
        if (this !== UsersResult_JsonCodec .lazyInstance.value) {
            return UsersResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UsersResult (
            (obj["items"] as unknown[]).map(item => UserInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return UsersResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return UsersResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#UsersResult'
    public baboonTypeIdentifier() {
        return UsersResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UsersResult_JsonCodec())
    public static get instance(): UsersResult_JsonCodec {
        return UsersResult_JsonCodec.lazyInstance.value
    }
}

export class UsersResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UsersResult, writer: BaboonBinWriter): void {
        if (this !== UsersResult_UEBACodec.lazyInstance.value) {
            UsersResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.items).length);
            for (const item of value.items) {
                UserInfo_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.items).length);
            for (const item of value.items) {
                UserInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UsersResult {
        if (this !== UsersResult_UEBACodec .lazyInstance.value) {
            return UsersResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => UserInfo_UEBACodec.instance.decode(ctx, reader));
        return new UsersResult(
            items,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return UsersResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return UsersResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#UsersResult'
    public baboonTypeIdentifier() {
        return UsersResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UsersResult_UEBACodec())
    public static get instance(): UsersResult_UEBACodec {
        return UsersResult_UEBACodec.lazyInstance.value
    }
}