import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Failure, Failure_JsonCodec, Failure_UEBACodec} from './Failure.js'
import {Item, Item_JsonCodec, Item_UEBACodec} from './Item.js'
import {Summary, Summary_JsonCodec, Summary_UEBACodec} from './Summary.js'

export type Result = Result_Page | Result_Detail | Result_Saved | Result_Submitted | Result_Renamed | Result_Refused

export const Result = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#Result',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#Result',
    jsonCodec(): Result_JsonCodec {
        return Result_JsonCodec.instance
    },
    binCodec(): Result_UEBACodec {
        return Result_UEBACodec.instance
    }
} as const

export class Result_Page implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Result]#Page' as const;
    private readonly _items: Array<Summary>;
    private readonly _nextOffset: number | undefined;

    constructor(items: Array<Summary>, nextOffset: number | undefined) {
        this._items = items
        this._nextOffset = nextOffset
    }

    public get items(): Array<Summary> {
        return this._items;
    }
    public get nextOffset(): number | undefined {
        return this._nextOffset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items,
            nextOffset: this._nextOffset !== undefined ? this._nextOffset : undefined
        };
    }

    public with(overrides: {items?: Array<Summary>; nextOffset?: number | undefined}): Result_Page {
        return new Result_Page(
            'items' in overrides ? overrides.items! : this._items,
            'nextOffset' in overrides ? overrides.nextOffset! : this._nextOffset
        );
    }

    public static fromPlain(obj: {items: Array<Summary>; nextOffset: number | undefined}): Result_Page {
        return new Result_Page(
            obj.items,
            obj.nextOffset
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Page.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Page.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Page'
    public baboonTypeIdentifier() {
        return Result_Page.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Result_Page.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Result_Page.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Result_Page.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Page.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Page_JsonCodec {
        return Result_Page_JsonCodec.instance
    }
    public static binCodec(): Result_Page_UEBACodec {
        return Result_Page_UEBACodec.instance
    }
}

export class Result_Page_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Page): unknown {
        if (this !== Result_Page_JsonCodec.lazyInstance.value) {
          return Result_Page_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => Summary_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextOffset": value.nextOffset === undefined ? null : value.nextOffset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Page {
        if (this !== Result_Page_JsonCodec .lazyInstance.value) {
            return Result_Page_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Page (
            (obj["items"] as unknown[]).map(item => Summary_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["nextOffset"] === undefined || obj["nextOffset"] === null ? undefined : obj["nextOffset"] === undefined || obj["nextOffset"] === null ? undefined : BaboonJsonDecode.i32(obj["nextOffset"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Page_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Page_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Page'
    public baboonTypeIdentifier() {
        return Result_Page_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Page_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Page_JsonCodec())
    public static get instance(): Result_Page_JsonCodec {
        return Result_Page_JsonCodec.lazyInstance.value
    }
}

export class Result_Page_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Page, writer: BaboonBinWriter): void {
        if (this !== Result_Page_UEBACodec.lazyInstance.value) {
            Result_Page_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                Summary_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                if (value.nextOffset === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.nextOffset);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.items).length);
            for (const item of value.items) {
                Summary_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.nextOffset === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.nextOffset);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Page {
        if (this !== Result_Page_UEBACodec .lazyInstance.value) {
            return Result_Page_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => Summary_UEBACodec.instance.decode(ctx, reader));
        const nextOffset = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new Result_Page(
            items,
            nextOffset,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Page_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Page_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Page'
    public baboonTypeIdentifier() {
        return Result_Page_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Page_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Page_UEBACodec())
    public static get instance(): Result_Page_UEBACodec {
        return Result_Page_UEBACodec.lazyInstance.value
    }
}

export class Result_Detail implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Result]#Detail' as const;
    private readonly _item: Item;

    constructor(item: Item) {
        this._item = item
    }

    public get item(): Item {
        return this._item;
    }

    public toJSON(): Record<string, unknown> {
        return {
            item: this._item
        };
    }

    public with(overrides: {item?: Item}): Result_Detail {
        return new Result_Detail(
            'item' in overrides ? overrides.item! : this._item
        );
    }

    public static fromPlain(obj: {item: Item}): Result_Detail {
        return new Result_Detail(
            obj.item
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Detail.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Detail.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Detail'
    public baboonTypeIdentifier() {
        return Result_Detail.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Result_Detail.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Result_Detail.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Result_Detail.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Detail.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Detail_JsonCodec {
        return Result_Detail_JsonCodec.instance
    }
    public static binCodec(): Result_Detail_UEBACodec {
        return Result_Detail_UEBACodec.instance
    }
}

export class Result_Detail_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Detail): unknown {
        if (this !== Result_Detail_JsonCodec.lazyInstance.value) {
          return Result_Detail_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "item": Item_JsonCodec.instance.encode(BaboonCodecContext.Default, value.item),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Detail {
        if (this !== Result_Detail_JsonCodec .lazyInstance.value) {
            return Result_Detail_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Detail (
            Item_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["item"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Detail_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Detail_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Detail'
    public baboonTypeIdentifier() {
        return Result_Detail_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Detail_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Detail_JsonCodec())
    public static get instance(): Result_Detail_JsonCodec {
        return Result_Detail_JsonCodec.lazyInstance.value
    }
}

export class Result_Detail_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Detail, writer: BaboonBinWriter): void {
        if (this !== Result_Detail_UEBACodec.lazyInstance.value) {
            Result_Detail_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Item_UEBACodec.instance.encode(ctx, value.item, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Item_UEBACodec.instance.encode(ctx, value.item, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Detail {
        if (this !== Result_Detail_UEBACodec .lazyInstance.value) {
            return Result_Detail_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const item = Item_UEBACodec.instance.decode(ctx, reader);
        return new Result_Detail(
            item,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Detail_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Detail_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Detail'
    public baboonTypeIdentifier() {
        return Result_Detail_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Detail_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Detail_UEBACodec())
    public static get instance(): Result_Detail_UEBACodec {
        return Result_Detail_UEBACodec.lazyInstance.value
    }
}

export class Result_Saved implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Result]#Saved' as const;
    private readonly _id: string;
    private readonly _revision: number;

    constructor(id: string, revision: number) {
        this._id = id
        this._revision = revision
    }

    public get id(): string {
        return this._id;
    }
    public get revision(): number {
        return this._revision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            revision: this._revision
        };
    }

    public with(overrides: {id?: string; revision?: number}): Result_Saved {
        return new Result_Saved(
            'id' in overrides ? overrides.id! : this._id,
            'revision' in overrides ? overrides.revision! : this._revision
        );
    }

    public static fromPlain(obj: {id: string; revision: number}): Result_Saved {
        return new Result_Saved(
            obj.id,
            obj.revision
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Saved.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Saved.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Saved'
    public baboonTypeIdentifier() {
        return Result_Saved.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Result_Saved.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Result_Saved.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Result_Saved.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Saved.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Saved_JsonCodec {
        return Result_Saved_JsonCodec.instance
    }
    public static binCodec(): Result_Saved_UEBACodec {
        return Result_Saved_UEBACodec.instance
    }
}

export class Result_Saved_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Saved): unknown {
        if (this !== Result_Saved_JsonCodec.lazyInstance.value) {
          return Result_Saved_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "revision": value.revision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Saved {
        if (this !== Result_Saved_JsonCodec .lazyInstance.value) {
            return Result_Saved_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Saved (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Saved_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Saved_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Saved'
    public baboonTypeIdentifier() {
        return Result_Saved_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Saved_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Saved_JsonCodec())
    public static get instance(): Result_Saved_JsonCodec {
        return Result_Saved_JsonCodec.lazyInstance.value
    }
}

export class Result_Saved_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Saved, writer: BaboonBinWriter): void {
        if (this !== Result_Saved_UEBACodec.lazyInstance.value) {
            Result_Saved_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeI32(writer, value.revision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Saved {
        if (this !== Result_Saved_UEBACodec .lazyInstance.value) {
            return Result_Saved_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const revision = BinTools.readI32(reader);
        return new Result_Saved(
            id,
            revision,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Saved_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Saved_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Saved'
    public baboonTypeIdentifier() {
        return Result_Saved_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Saved_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Saved_UEBACodec())
    public static get instance(): Result_Saved_UEBACodec {
        return Result_Saved_UEBACodec.lazyInstance.value
    }
}

export class Result_Submitted implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Result]#Submitted' as const;
    private readonly _busy: boolean;

    constructor(busy: boolean) {
        this._busy = busy
    }

    public get busy(): boolean {
        return this._busy;
    }

    public toJSON(): Record<string, unknown> {
        return {
            busy: this._busy
        };
    }

    public with(overrides: {busy?: boolean}): Result_Submitted {
        return new Result_Submitted(
            'busy' in overrides ? overrides.busy! : this._busy
        );
    }

    public static fromPlain(obj: {busy: boolean}): Result_Submitted {
        return new Result_Submitted(
            obj.busy
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Submitted.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Submitted.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Submitted'
    public baboonTypeIdentifier() {
        return Result_Submitted.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Result_Submitted.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Result_Submitted.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Result_Submitted.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Submitted.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Submitted_JsonCodec {
        return Result_Submitted_JsonCodec.instance
    }
    public static binCodec(): Result_Submitted_UEBACodec {
        return Result_Submitted_UEBACodec.instance
    }
}

export class Result_Submitted_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Submitted): unknown {
        if (this !== Result_Submitted_JsonCodec.lazyInstance.value) {
          return Result_Submitted_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "busy": value.busy,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Submitted {
        if (this !== Result_Submitted_JsonCodec .lazyInstance.value) {
            return Result_Submitted_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Submitted (
            obj["busy"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Submitted_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Submitted_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Submitted'
    public baboonTypeIdentifier() {
        return Result_Submitted_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Submitted_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Submitted_JsonCodec())
    public static get instance(): Result_Submitted_JsonCodec {
        return Result_Submitted_JsonCodec.lazyInstance.value
    }
}

export class Result_Submitted_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Submitted, writer: BaboonBinWriter): void {
        if (this !== Result_Submitted_UEBACodec.lazyInstance.value) {
            Result_Submitted_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.busy);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.busy);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Submitted {
        if (this !== Result_Submitted_UEBACodec .lazyInstance.value) {
            return Result_Submitted_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const busy = BinTools.readBool(reader);
        return new Result_Submitted(
            busy,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Submitted_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Submitted_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Submitted'
    public baboonTypeIdentifier() {
        return Result_Submitted_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Submitted_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Submitted_UEBACodec())
    public static get instance(): Result_Submitted_UEBACodec {
        return Result_Submitted_UEBACodec.lazyInstance.value
    }
}

export class Result_Renamed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Result]#Renamed' as const;
    private readonly _name: string;

    constructor(name: string) {
        this._name = name
    }

    public get name(): string {
        return this._name;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name
        };
    }

    public with(overrides: {name?: string}): Result_Renamed {
        return new Result_Renamed(
            'name' in overrides ? overrides.name! : this._name
        );
    }

    public static fromPlain(obj: {name: string}): Result_Renamed {
        return new Result_Renamed(
            obj.name
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Renamed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Renamed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Renamed'
    public baboonTypeIdentifier() {
        return Result_Renamed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Result_Renamed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Result_Renamed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Result_Renamed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Renamed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Renamed_JsonCodec {
        return Result_Renamed_JsonCodec.instance
    }
    public static binCodec(): Result_Renamed_UEBACodec {
        return Result_Renamed_UEBACodec.instance
    }
}

export class Result_Renamed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Renamed): unknown {
        if (this !== Result_Renamed_JsonCodec.lazyInstance.value) {
          return Result_Renamed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Renamed {
        if (this !== Result_Renamed_JsonCodec .lazyInstance.value) {
            return Result_Renamed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Renamed (
            obj["name"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Renamed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Renamed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Renamed'
    public baboonTypeIdentifier() {
        return Result_Renamed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Renamed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Renamed_JsonCodec())
    public static get instance(): Result_Renamed_JsonCodec {
        return Result_Renamed_JsonCodec.lazyInstance.value
    }
}

export class Result_Renamed_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Renamed, writer: BaboonBinWriter): void {
        if (this !== Result_Renamed_UEBACodec.lazyInstance.value) {
            Result_Renamed_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Renamed {
        if (this !== Result_Renamed_UEBACodec .lazyInstance.value) {
            return Result_Renamed_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        return new Result_Renamed(
            name,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Renamed_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Renamed_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Renamed'
    public baboonTypeIdentifier() {
        return Result_Renamed_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Renamed_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Renamed_UEBACodec())
    public static get instance(): Result_Renamed_UEBACodec {
        return Result_Renamed_UEBACodec.lazyInstance.value
    }
}

export class Result_Refused implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Result]#Refused' as const;
    private readonly _code: Failure;

    constructor(code: Failure) {
        this._code = code
    }

    public get code(): Failure {
        return this._code;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code
        };
    }

    public with(overrides: {code?: Failure}): Result_Refused {
        return new Result_Refused(
            'code' in overrides ? overrides.code! : this._code
        );
    }

    public static fromPlain(obj: {code: Failure}): Result_Refused {
        return new Result_Refused(
            obj.code
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Refused.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Refused.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Refused'
    public baboonTypeIdentifier() {
        return Result_Refused.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Result_Refused.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Result_Refused.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Result_Refused.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Refused.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Refused_JsonCodec {
        return Result_Refused_JsonCodec.instance
    }
    public static binCodec(): Result_Refused_UEBACodec {
        return Result_Refused_UEBACodec.instance
    }
}

export class Result_Refused_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Refused): unknown {
        if (this !== Result_Refused_JsonCodec.lazyInstance.value) {
          return Result_Refused_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": Failure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.code),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Refused {
        if (this !== Result_Refused_JsonCodec .lazyInstance.value) {
            return Result_Refused_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Refused (
            Failure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["code"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Refused_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Refused_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Refused'
    public baboonTypeIdentifier() {
        return Result_Refused_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Refused_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Refused_JsonCodec())
    public static get instance(): Result_Refused_JsonCodec {
        return Result_Refused_JsonCodec.lazyInstance.value
    }
}

export class Result_Refused_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Refused, writer: BaboonBinWriter): void {
        if (this !== Result_Refused_UEBACodec.lazyInstance.value) {
            Result_Refused_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Failure_UEBACodec.instance.encode(ctx, value.code, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Failure_UEBACodec.instance.encode(ctx, value.code, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Refused {
        if (this !== Result_Refused_UEBACodec .lazyInstance.value) {
            return Result_Refused_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = Failure_UEBACodec.instance.decode(ctx, reader);
        return new Result_Refused(
            code,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_Refused_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_Refused_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Result]#Refused'
    public baboonTypeIdentifier() {
        return Result_Refused_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Refused_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Refused_UEBACodec())
    public static get instance(): Result_Refused_UEBACodec {
        return Result_Refused_UEBACodec.lazyInstance.value
    }
}


export class Result_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result): unknown {
        if (this !== Result_JsonCodec.lazyInstance.value) {
          return Result_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Result_Page) {
                return { "Page": Result_Page_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Detail) {
                return { "Detail": Result_Detail_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Saved) {
                return { "Saved": Result_Saved_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Submitted) {
                return { "Submitted": Result_Submitted_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Renamed) {
                return { "Renamed": Result_Renamed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Refused) {
                return { "Refused": Result_Refused_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result {
        if (this !== Result_JsonCodec .lazyInstance.value) {
            return Result_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Page": return Result_Page_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Detail": return Result_Detail_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Saved": return Result_Saved_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Submitted": return Result_Submitted_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Renamed": return Result_Renamed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Refused": return Result_Refused_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Result'
    public baboonTypeIdentifier() {
        return Result_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_JsonCodec())
    public static get instance(): Result_JsonCodec {
        return Result_JsonCodec.lazyInstance.value
    }
}

export class Result_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result, writer: BaboonBinWriter): void {
        if (this !== Result_UEBACodec.lazyInstance.value) {
            Result_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Result_Page) {
                BinTools.writeByte(writer, 0);
                Result_Page_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Detail) {
                BinTools.writeByte(writer, 1);
                Result_Detail_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Saved) {
                BinTools.writeByte(writer, 2);
                Result_Saved_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Submitted) {
                BinTools.writeByte(writer, 3);
                Result_Submitted_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Renamed) {
                BinTools.writeByte(writer, 4);
                Result_Renamed_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Refused) {
                BinTools.writeByte(writer, 5);
                Result_Refused_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result {
        if (this !== Result_UEBACodec .lazyInstance.value) {
            return Result_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Result_Page_UEBACodec.instance.decode(ctx, reader)
                case 1: return Result_Detail_UEBACodec.instance.decode(ctx, reader)
                case 2: return Result_Saved_UEBACodec.instance.decode(ctx, reader)
                case 3: return Result_Submitted_UEBACodec.instance.decode(ctx, reader)
                case 4: return Result_Renamed_UEBACodec.instance.decode(ctx, reader)
                case 5: return Result_Refused_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Result_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Result_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Result'
    public baboonTypeIdentifier() {
        return Result_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_UEBACodec())
    public static get instance(): Result_UEBACodec {
        return Result_UEBACodec.lazyInstance.value
    }
}