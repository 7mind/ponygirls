import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Change, Change_JsonCodec, Change_UEBACodec} from './Change.js'

export type Command = Command_ListInbox | Command_ReadItem | Command_UpdateItem | Command_Prompt | Command_Rename

export const Command = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#Command',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#Command',
    jsonCodec(): Command_JsonCodec {
        return Command_JsonCodec.instance
    },
    binCodec(): Command_UEBACodec {
        return Command_UEBACodec.instance
    }
} as const

export class Command_ListInbox implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Command]#ListInbox' as const;
    private readonly _pendingOnly: boolean;
    private readonly _offset: number;

    constructor(pendingOnly: boolean, offset: number) {
        this._pendingOnly = pendingOnly
        this._offset = offset
    }

    public get pendingOnly(): boolean {
        return this._pendingOnly;
    }
    public get offset(): number {
        return this._offset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            pendingOnly: this._pendingOnly,
            offset: this._offset
        };
    }

    public with(overrides: {pendingOnly?: boolean; offset?: number}): Command_ListInbox {
        return new Command_ListInbox(
            'pendingOnly' in overrides ? overrides.pendingOnly! : this._pendingOnly,
            'offset' in overrides ? overrides.offset! : this._offset
        );
    }

    public static fromPlain(obj: {pendingOnly: boolean; offset: number}): Command_ListInbox {
        return new Command_ListInbox(
            obj.pendingOnly,
            obj.offset
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_ListInbox.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_ListInbox.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#ListInbox'
    public baboonTypeIdentifier() {
        return Command_ListInbox.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Command_ListInbox.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Command_ListInbox.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Command_ListInbox.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListInbox.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_ListInbox_JsonCodec {
        return Command_ListInbox_JsonCodec.instance
    }
    public static binCodec(): Command_ListInbox_UEBACodec {
        return Command_ListInbox_UEBACodec.instance
    }
}

export class Command_ListInbox_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_ListInbox): unknown {
        if (this !== Command_ListInbox_JsonCodec.lazyInstance.value) {
          return Command_ListInbox_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "pendingOnly": value.pendingOnly,
            "offset": value.offset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_ListInbox {
        if (this !== Command_ListInbox_JsonCodec .lazyInstance.value) {
            return Command_ListInbox_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_ListInbox (
            obj["pendingOnly"] as boolean,
            BaboonJsonDecode.i32(obj["offset"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_ListInbox_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_ListInbox_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#ListInbox'
    public baboonTypeIdentifier() {
        return Command_ListInbox_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListInbox_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ListInbox_JsonCodec())
    public static get instance(): Command_ListInbox_JsonCodec {
        return Command_ListInbox_JsonCodec.lazyInstance.value
    }
}

export class Command_ListInbox_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_ListInbox, writer: BaboonBinWriter): void {
        if (this !== Command_ListInbox_UEBACodec.lazyInstance.value) {
            Command_ListInbox_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.pendingOnly);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.pendingOnly);
            BinTools.writeI32(writer, value.offset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_ListInbox {
        if (this !== Command_ListInbox_UEBACodec .lazyInstance.value) {
            return Command_ListInbox_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const pendingOnly = BinTools.readBool(reader);
        const offset = BinTools.readI32(reader);
        return new Command_ListInbox(
            pendingOnly,
            offset,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_ListInbox_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_ListInbox_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#ListInbox'
    public baboonTypeIdentifier() {
        return Command_ListInbox_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ListInbox_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ListInbox_UEBACodec())
    public static get instance(): Command_ListInbox_UEBACodec {
        return Command_ListInbox_UEBACodec.lazyInstance.value
    }
}

export class Command_ReadItem implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Command]#ReadItem' as const;
    private readonly _id: string;
    private readonly _activityOffset: number;

    constructor(id: string, activityOffset: number) {
        this._id = id
        this._activityOffset = activityOffset
    }

    public get id(): string {
        return this._id;
    }
    public get activityOffset(): number {
        return this._activityOffset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            activityOffset: this._activityOffset
        };
    }

    public with(overrides: {id?: string; activityOffset?: number}): Command_ReadItem {
        return new Command_ReadItem(
            'id' in overrides ? overrides.id! : this._id,
            'activityOffset' in overrides ? overrides.activityOffset! : this._activityOffset
        );
    }

    public static fromPlain(obj: {id: string; activityOffset: number}): Command_ReadItem {
        return new Command_ReadItem(
            obj.id,
            obj.activityOffset
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_ReadItem.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_ReadItem.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#ReadItem'
    public baboonTypeIdentifier() {
        return Command_ReadItem.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Command_ReadItem.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Command_ReadItem.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Command_ReadItem.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ReadItem.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_ReadItem_JsonCodec {
        return Command_ReadItem_JsonCodec.instance
    }
    public static binCodec(): Command_ReadItem_UEBACodec {
        return Command_ReadItem_UEBACodec.instance
    }
}

export class Command_ReadItem_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_ReadItem): unknown {
        if (this !== Command_ReadItem_JsonCodec.lazyInstance.value) {
          return Command_ReadItem_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "activityOffset": value.activityOffset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_ReadItem {
        if (this !== Command_ReadItem_JsonCodec .lazyInstance.value) {
            return Command_ReadItem_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_ReadItem (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["activityOffset"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_ReadItem_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_ReadItem_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#ReadItem'
    public baboonTypeIdentifier() {
        return Command_ReadItem_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ReadItem_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ReadItem_JsonCodec())
    public static get instance(): Command_ReadItem_JsonCodec {
        return Command_ReadItem_JsonCodec.lazyInstance.value
    }
}

export class Command_ReadItem_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_ReadItem, writer: BaboonBinWriter): void {
        if (this !== Command_ReadItem_UEBACodec.lazyInstance.value) {
            Command_ReadItem_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.activityOffset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeI32(writer, value.activityOffset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_ReadItem {
        if (this !== Command_ReadItem_UEBACodec .lazyInstance.value) {
            return Command_ReadItem_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const activityOffset = BinTools.readI32(reader);
        return new Command_ReadItem(
            id,
            activityOffset,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_ReadItem_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_ReadItem_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#ReadItem'
    public baboonTypeIdentifier() {
        return Command_ReadItem_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_ReadItem_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_ReadItem_UEBACodec())
    public static get instance(): Command_ReadItem_UEBACodec {
        return Command_ReadItem_UEBACodec.lazyInstance.value
    }
}

export class Command_UpdateItem implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Command]#UpdateItem' as const;
    private readonly _id: string;
    private readonly _revision: number;
    private readonly _change: Change;

    constructor(id: string, revision: number, change: Change) {
        this._id = id
        this._revision = revision
        this._change = change
    }

    public get id(): string {
        return this._id;
    }
    public get revision(): number {
        return this._revision;
    }
    public get change(): Change {
        return this._change;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            revision: this._revision,
            change: this._change
        };
    }

    public with(overrides: {id?: string; revision?: number; change?: Change}): Command_UpdateItem {
        return new Command_UpdateItem(
            'id' in overrides ? overrides.id! : this._id,
            'revision' in overrides ? overrides.revision! : this._revision,
            'change' in overrides ? overrides.change! : this._change
        );
    }

    public static fromPlain(obj: {id: string; revision: number; change: Change}): Command_UpdateItem {
        return new Command_UpdateItem(
            obj.id,
            obj.revision,
            obj.change
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_UpdateItem.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_UpdateItem.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#UpdateItem'
    public baboonTypeIdentifier() {
        return Command_UpdateItem.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Command_UpdateItem.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Command_UpdateItem.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Command_UpdateItem.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_UpdateItem.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_UpdateItem_JsonCodec {
        return Command_UpdateItem_JsonCodec.instance
    }
    public static binCodec(): Command_UpdateItem_UEBACodec {
        return Command_UpdateItem_UEBACodec.instance
    }
}

export class Command_UpdateItem_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_UpdateItem): unknown {
        if (this !== Command_UpdateItem_JsonCodec.lazyInstance.value) {
          return Command_UpdateItem_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "revision": value.revision,
            "change": Change_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_UpdateItem {
        if (this !== Command_UpdateItem_JsonCodec .lazyInstance.value) {
            return Command_UpdateItem_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_UpdateItem (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            Change_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_UpdateItem_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_UpdateItem_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#UpdateItem'
    public baboonTypeIdentifier() {
        return Command_UpdateItem_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_UpdateItem_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_UpdateItem_JsonCodec())
    public static get instance(): Command_UpdateItem_JsonCodec {
        return Command_UpdateItem_JsonCodec.lazyInstance.value
    }
}

export class Command_UpdateItem_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_UpdateItem, writer: BaboonBinWriter): void {
        if (this !== Command_UpdateItem_UEBACodec.lazyInstance.value) {
            Command_UpdateItem_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Change_UEBACodec.instance.encode(ctx, value.change, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeI32(writer, value.revision);
            Change_UEBACodec.instance.encode(ctx, value.change, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_UpdateItem {
        if (this !== Command_UpdateItem_UEBACodec .lazyInstance.value) {
            return Command_UpdateItem_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const revision = BinTools.readI32(reader);
        const change = Change_UEBACodec.instance.decode(ctx, reader);
        return new Command_UpdateItem(
            id,
            revision,
            change,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_UpdateItem_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_UpdateItem_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#UpdateItem'
    public baboonTypeIdentifier() {
        return Command_UpdateItem_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_UpdateItem_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_UpdateItem_UEBACodec())
    public static get instance(): Command_UpdateItem_UEBACodec {
        return Command_UpdateItem_UEBACodec.lazyInstance.value
    }
}

export class Command_Prompt implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Command]#Prompt' as const;
    private readonly _text: string;

    constructor(text: string) {
        this._text = text
    }

    public get text(): string {
        return this._text;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text
        };
    }

    public with(overrides: {text?: string}): Command_Prompt {
        return new Command_Prompt(
            'text' in overrides ? overrides.text! : this._text
        );
    }

    public static fromPlain(obj: {text: string}): Command_Prompt {
        return new Command_Prompt(
            obj.text
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_Prompt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_Prompt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#Prompt'
    public baboonTypeIdentifier() {
        return Command_Prompt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Command_Prompt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Command_Prompt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Command_Prompt.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Prompt.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Prompt_JsonCodec {
        return Command_Prompt_JsonCodec.instance
    }
    public static binCodec(): Command_Prompt_UEBACodec {
        return Command_Prompt_UEBACodec.instance
    }
}

export class Command_Prompt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Prompt): unknown {
        if (this !== Command_Prompt_JsonCodec.lazyInstance.value) {
          return Command_Prompt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Prompt {
        if (this !== Command_Prompt_JsonCodec .lazyInstance.value) {
            return Command_Prompt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Prompt (
            obj["text"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_Prompt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_Prompt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#Prompt'
    public baboonTypeIdentifier() {
        return Command_Prompt_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Prompt_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Prompt_JsonCodec())
    public static get instance(): Command_Prompt_JsonCodec {
        return Command_Prompt_JsonCodec.lazyInstance.value
    }
}

export class Command_Prompt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Prompt, writer: BaboonBinWriter): void {
        if (this !== Command_Prompt_UEBACodec.lazyInstance.value) {
            Command_Prompt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Prompt {
        if (this !== Command_Prompt_UEBACodec .lazyInstance.value) {
            return Command_Prompt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        return new Command_Prompt(
            text,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_Prompt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_Prompt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#Prompt'
    public baboonTypeIdentifier() {
        return Command_Prompt_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Prompt_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Prompt_UEBACodec())
    public static get instance(): Command_Prompt_UEBACodec {
        return Command_Prompt_UEBACodec.lazyInstance.value
    }
}

export class Command_Rename implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Command]#Rename' as const;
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

    public with(overrides: {name?: string}): Command_Rename {
        return new Command_Rename(
            'name' in overrides ? overrides.name! : this._name
        );
    }

    public static fromPlain(obj: {name: string}): Command_Rename {
        return new Command_Rename(
            obj.name
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_Rename.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_Rename.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#Rename'
    public baboonTypeIdentifier() {
        return Command_Rename.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Command_Rename.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Command_Rename.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Command_Rename.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Rename.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Command_Rename_JsonCodec {
        return Command_Rename_JsonCodec.instance
    }
    public static binCodec(): Command_Rename_UEBACodec {
        return Command_Rename_UEBACodec.instance
    }
}

export class Command_Rename_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command_Rename): unknown {
        if (this !== Command_Rename_JsonCodec.lazyInstance.value) {
          return Command_Rename_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command_Rename {
        if (this !== Command_Rename_JsonCodec .lazyInstance.value) {
            return Command_Rename_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Command_Rename (
            obj["name"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_Rename_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_Rename_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#Rename'
    public baboonTypeIdentifier() {
        return Command_Rename_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Rename_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Rename_JsonCodec())
    public static get instance(): Command_Rename_JsonCodec {
        return Command_Rename_JsonCodec.lazyInstance.value
    }
}

export class Command_Rename_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command_Rename, writer: BaboonBinWriter): void {
        if (this !== Command_Rename_UEBACodec.lazyInstance.value) {
            Command_Rename_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command_Rename {
        if (this !== Command_Rename_UEBACodec .lazyInstance.value) {
            return Command_Rename_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        return new Command_Rename(
            name,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_Rename_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_Rename_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Command]#Rename'
    public baboonTypeIdentifier() {
        return Command_Rename_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_Rename_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_Rename_UEBACodec())
    public static get instance(): Command_Rename_UEBACodec {
        return Command_Rename_UEBACodec.lazyInstance.value
    }
}


export class Command_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Command): unknown {
        if (this !== Command_JsonCodec.lazyInstance.value) {
          return Command_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Command_ListInbox) {
                return { "ListInbox": Command_ListInbox_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_ReadItem) {
                return { "ReadItem": Command_ReadItem_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_UpdateItem) {
                return { "UpdateItem": Command_UpdateItem_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_Prompt) {
                return { "Prompt": Command_Prompt_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Command_Rename) {
                return { "Rename": Command_Rename_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Command {
        if (this !== Command_JsonCodec .lazyInstance.value) {
            return Command_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "ListInbox": return Command_ListInbox_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ReadItem": return Command_ReadItem_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "UpdateItem": return Command_UpdateItem_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Prompt": return Command_Prompt_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Rename": return Command_Rename_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Command'
    public baboonTypeIdentifier() {
        return Command_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_JsonCodec())
    public static get instance(): Command_JsonCodec {
        return Command_JsonCodec.lazyInstance.value
    }
}

export class Command_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Command, writer: BaboonBinWriter): void {
        if (this !== Command_UEBACodec.lazyInstance.value) {
            Command_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Command_ListInbox) {
                BinTools.writeByte(writer, 0);
                Command_ListInbox_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_ReadItem) {
                BinTools.writeByte(writer, 1);
                Command_ReadItem_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_UpdateItem) {
                BinTools.writeByte(writer, 2);
                Command_UpdateItem_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_Prompt) {
                BinTools.writeByte(writer, 3);
                Command_Prompt_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Command_Rename) {
                BinTools.writeByte(writer, 4);
                Command_Rename_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Command {
        if (this !== Command_UEBACodec .lazyInstance.value) {
            return Command_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Command_ListInbox_UEBACodec.instance.decode(ctx, reader)
                case 1: return Command_ReadItem_UEBACodec.instance.decode(ctx, reader)
                case 2: return Command_UpdateItem_UEBACodec.instance.decode(ctx, reader)
                case 3: return Command_Prompt_UEBACodec.instance.decode(ctx, reader)
                case 4: return Command_Rename_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Command_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Command_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Command'
    public baboonTypeIdentifier() {
        return Command_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Command'
    public baboonAdtTypeIdentifier() {
        return Command_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Command_UEBACodec())
    public static get instance(): Command_UEBACodec {
        return Command_UEBACodec.lazyInstance.value
    }
}