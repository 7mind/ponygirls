import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Replacement, Replacement_JsonCodec, Replacement_UEBACodec} from './Replacement.js'

export type ToolRequest = ToolRequest_Read | ToolRequest_Bash | ToolRequest_Edit | ToolRequest_Write | ToolRequest_Grep | ToolRequest_Find | ToolRequest_Ls

export const ToolRequest = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'rites.tools',
    BaboonTypeIdentifier: 'rites.tools/:#ToolRequest',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'rites.tools/:#ToolRequest',
    jsonCodec(): ToolRequest_JsonCodec {
        return ToolRequest_JsonCodec.instance
    },
    binCodec(): ToolRequest_UEBACodec {
        return ToolRequest_UEBACodec.instance
    }
} as const

export class ToolRequest_Read implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Read' as const;
    private readonly _path: string;
    private readonly _offset: number | undefined;
    private readonly _limit: number | undefined;

    constructor(path: string, offset: number | undefined, limit: number | undefined) {
        this._path = path
        this._offset = offset
        this._limit = limit
    }

    public get path(): string {
        return this._path;
    }
    public get offset(): number | undefined {
        return this._offset;
    }
    public get limit(): number | undefined {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path,
            offset: this._offset !== undefined ? this._offset : undefined,
            limit: this._limit !== undefined ? this._limit : undefined
        };
    }

    public with(overrides: {path?: string; offset?: number | undefined; limit?: number | undefined}): ToolRequest_Read {
        return new ToolRequest_Read(
            'path' in overrides ? overrides.path! : this._path,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {path: string; offset: number | undefined; limit: number | undefined}): ToolRequest_Read {
        return new ToolRequest_Read(
            obj.path,
            obj.offset,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Read.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Read.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Read'
    public baboonTypeIdentifier() {
        return ToolRequest_Read.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Read.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Read.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Read.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Read.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Read_JsonCodec {
        return ToolRequest_Read_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Read_UEBACodec {
        return ToolRequest_Read_UEBACodec.instance
    }
}

export class ToolRequest_Read_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Read): unknown {
        if (this !== ToolRequest_Read_JsonCodec.lazyInstance.value) {
          return ToolRequest_Read_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
            "offset": value.offset === undefined ? null : value.offset,
            "limit": value.limit === undefined ? null : value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Read {
        if (this !== ToolRequest_Read_JsonCodec .lazyInstance.value) {
            return ToolRequest_Read_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Read (
            obj["path"] as string,
            obj["offset"] === undefined || obj["offset"] === null ? undefined : obj["offset"] === undefined || obj["offset"] === null ? undefined : obj["offset"] as number,
            obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Read_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Read_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Read'
    public baboonTypeIdentifier() {
        return ToolRequest_Read_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Read_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Read_JsonCodec())
    public static get instance(): ToolRequest_Read_JsonCodec {
        return ToolRequest_Read_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Read_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Read, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Read_UEBACodec.lazyInstance.value) {
            ToolRequest_Read_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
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
                if (value.offset === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.offset);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.limit === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.limit);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.path);
            if (value.offset === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.offset);
            }
            if (value.limit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.limit);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Read {
        if (this !== ToolRequest_Read_UEBACodec .lazyInstance.value) {
            return ToolRequest_Read_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const offset = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const limit = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolRequest_Read(
            path,
            offset,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Read_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Read_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Read'
    public baboonTypeIdentifier() {
        return ToolRequest_Read_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Read_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Read_UEBACodec())
    public static get instance(): ToolRequest_Read_UEBACodec {
        return ToolRequest_Read_UEBACodec.lazyInstance.value
    }
}

export class ToolRequest_Bash implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Bash' as const;
    private readonly _command: string;
    private readonly _timeout: number | undefined;

    constructor(command: string, timeout: number | undefined) {
        this._command = command
        this._timeout = timeout
    }

    public get command(): string {
        return this._command;
    }
    public get timeout(): number | undefined {
        return this._timeout;
    }

    public toJSON(): Record<string, unknown> {
        return {
            command: this._command,
            timeout: this._timeout !== undefined ? this._timeout : undefined
        };
    }

    public with(overrides: {command?: string; timeout?: number | undefined}): ToolRequest_Bash {
        return new ToolRequest_Bash(
            'command' in overrides ? overrides.command! : this._command,
            'timeout' in overrides ? overrides.timeout! : this._timeout
        );
    }

    public static fromPlain(obj: {command: string; timeout: number | undefined}): ToolRequest_Bash {
        return new ToolRequest_Bash(
            obj.command,
            obj.timeout
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Bash.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Bash.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Bash'
    public baboonTypeIdentifier() {
        return ToolRequest_Bash.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Bash.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Bash.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Bash.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Bash.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Bash_JsonCodec {
        return ToolRequest_Bash_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Bash_UEBACodec {
        return ToolRequest_Bash_UEBACodec.instance
    }
}

export class ToolRequest_Bash_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Bash): unknown {
        if (this !== ToolRequest_Bash_JsonCodec.lazyInstance.value) {
          return ToolRequest_Bash_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "command": value.command,
            "timeout": value.timeout === undefined ? null : value.timeout,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Bash {
        if (this !== ToolRequest_Bash_JsonCodec .lazyInstance.value) {
            return ToolRequest_Bash_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Bash (
            obj["command"] as string,
            obj["timeout"] === undefined || obj["timeout"] === null ? undefined : obj["timeout"] === undefined || obj["timeout"] === null ? undefined : obj["timeout"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Bash_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Bash_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Bash'
    public baboonTypeIdentifier() {
        return ToolRequest_Bash_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Bash_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Bash_JsonCodec())
    public static get instance(): ToolRequest_Bash_JsonCodec {
        return ToolRequest_Bash_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Bash_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Bash, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Bash_UEBACodec.lazyInstance.value) {
            ToolRequest_Bash_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.command);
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
                if (value.timeout === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.timeout);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.command);
            if (value.timeout === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.timeout);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Bash {
        if (this !== ToolRequest_Bash_UEBACodec .lazyInstance.value) {
            return ToolRequest_Bash_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const command = BinTools.readString(reader);
        const timeout = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolRequest_Bash(
            command,
            timeout,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Bash_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Bash_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Bash'
    public baboonTypeIdentifier() {
        return ToolRequest_Bash_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Bash_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Bash_UEBACodec())
    public static get instance(): ToolRequest_Bash_UEBACodec {
        return ToolRequest_Bash_UEBACodec.lazyInstance.value
    }
}

export class ToolRequest_Edit implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Edit' as const;
    private readonly _path: string;
    private readonly _edits: Array<Replacement>;

    constructor(path: string, edits: Array<Replacement>) {
        this._path = path
        this._edits = edits
    }

    public get path(): string {
        return this._path;
    }
    public get edits(): Array<Replacement> {
        return this._edits;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path,
            edits: this._edits
        };
    }

    public with(overrides: {path?: string; edits?: Array<Replacement>}): ToolRequest_Edit {
        return new ToolRequest_Edit(
            'path' in overrides ? overrides.path! : this._path,
            'edits' in overrides ? overrides.edits! : this._edits
        );
    }

    public static fromPlain(obj: {path: string; edits: Array<Replacement>}): ToolRequest_Edit {
        return new ToolRequest_Edit(
            obj.path,
            obj.edits
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Edit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Edit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Edit'
    public baboonTypeIdentifier() {
        return ToolRequest_Edit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Edit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Edit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Edit.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Edit.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Edit_JsonCodec {
        return ToolRequest_Edit_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Edit_UEBACodec {
        return ToolRequest_Edit_UEBACodec.instance
    }
}

export class ToolRequest_Edit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Edit): unknown {
        if (this !== ToolRequest_Edit_JsonCodec.lazyInstance.value) {
          return ToolRequest_Edit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
            "edits": Array.from(value.edits).map(item => Replacement_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Edit {
        if (this !== ToolRequest_Edit_JsonCodec .lazyInstance.value) {
            return ToolRequest_Edit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Edit (
            obj["path"] as string,
            (obj["edits"] as unknown[]).map(item => Replacement_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Edit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Edit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Edit'
    public baboonTypeIdentifier() {
        return ToolRequest_Edit_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Edit_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Edit_JsonCodec())
    public static get instance(): ToolRequest_Edit_JsonCodec {
        return ToolRequest_Edit_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Edit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Edit, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Edit_UEBACodec.lazyInstance.value) {
            ToolRequest_Edit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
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
                BinTools.writeI32(buffer, Array.from(value.edits).length);
            for (const item of value.edits) {
                Replacement_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeString(writer, value.path);
            BinTools.writeI32(writer, Array.from(value.edits).length);
            for (const item of value.edits) {
                Replacement_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Edit {
        if (this !== ToolRequest_Edit_UEBACodec .lazyInstance.value) {
            return ToolRequest_Edit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const edits = Array.from({ length: BinTools.readCount(reader) }, () => Replacement_UEBACodec.instance.decode(ctx, reader));
        return new ToolRequest_Edit(
            path,
            edits,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Edit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Edit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Edit'
    public baboonTypeIdentifier() {
        return ToolRequest_Edit_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Edit_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Edit_UEBACodec())
    public static get instance(): ToolRequest_Edit_UEBACodec {
        return ToolRequest_Edit_UEBACodec.lazyInstance.value
    }
}

export class ToolRequest_Write implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Write' as const;
    private readonly _path: string;
    private readonly _content: string;

    constructor(path: string, content: string) {
        this._path = path
        this._content = content
    }

    public get path(): string {
        return this._path;
    }
    public get content(): string {
        return this._content;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path,
            content: this._content
        };
    }

    public with(overrides: {path?: string; content?: string}): ToolRequest_Write {
        return new ToolRequest_Write(
            'path' in overrides ? overrides.path! : this._path,
            'content' in overrides ? overrides.content! : this._content
        );
    }

    public static fromPlain(obj: {path: string; content: string}): ToolRequest_Write {
        return new ToolRequest_Write(
            obj.path,
            obj.content
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Write.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Write.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Write'
    public baboonTypeIdentifier() {
        return ToolRequest_Write.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Write.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Write.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Write.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Write.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Write_JsonCodec {
        return ToolRequest_Write_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Write_UEBACodec {
        return ToolRequest_Write_UEBACodec.instance
    }
}

export class ToolRequest_Write_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Write): unknown {
        if (this !== ToolRequest_Write_JsonCodec.lazyInstance.value) {
          return ToolRequest_Write_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
            "content": value.content,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Write {
        if (this !== ToolRequest_Write_JsonCodec .lazyInstance.value) {
            return ToolRequest_Write_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Write (
            obj["path"] as string,
            obj["content"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Write_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Write_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Write'
    public baboonTypeIdentifier() {
        return ToolRequest_Write_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Write_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Write_JsonCodec())
    public static get instance(): ToolRequest_Write_JsonCodec {
        return ToolRequest_Write_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Write_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Write, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Write_UEBACodec.lazyInstance.value) {
            ToolRequest_Write_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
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
                BinTools.writeString(buffer, value.content);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.path);
            BinTools.writeString(writer, value.content);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Write {
        if (this !== ToolRequest_Write_UEBACodec .lazyInstance.value) {
            return ToolRequest_Write_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const content = BinTools.readString(reader);
        return new ToolRequest_Write(
            path,
            content,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Write_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Write_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Write'
    public baboonTypeIdentifier() {
        return ToolRequest_Write_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Write_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Write_UEBACodec())
    public static get instance(): ToolRequest_Write_UEBACodec {
        return ToolRequest_Write_UEBACodec.lazyInstance.value
    }
}

export class ToolRequest_Grep implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Grep' as const;
    private readonly _pattern: string;
    private readonly _path: string | undefined;
    private readonly _glob: string | undefined;
    private readonly _ignoreCase: boolean | undefined;
    private readonly _literal: boolean | undefined;
    private readonly _context: number | undefined;
    private readonly _limit: number | undefined;

    constructor(pattern: string, path: string | undefined, glob: string | undefined, ignoreCase: boolean | undefined, literal: boolean | undefined, context: number | undefined, limit: number | undefined) {
        this._pattern = pattern
        this._path = path
        this._glob = glob
        this._ignoreCase = ignoreCase
        this._literal = literal
        this._context = context
        this._limit = limit
    }

    public get pattern(): string {
        return this._pattern;
    }
    public get path(): string | undefined {
        return this._path;
    }
    public get glob(): string | undefined {
        return this._glob;
    }
    public get ignoreCase(): boolean | undefined {
        return this._ignoreCase;
    }
    public get literal(): boolean | undefined {
        return this._literal;
    }
    public get context(): number | undefined {
        return this._context;
    }
    public get limit(): number | undefined {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            pattern: this._pattern,
            path: this._path !== undefined ? this._path : undefined,
            glob: this._glob !== undefined ? this._glob : undefined,
            ignoreCase: this._ignoreCase !== undefined ? this._ignoreCase : undefined,
            literal: this._literal !== undefined ? this._literal : undefined,
            context: this._context !== undefined ? this._context : undefined,
            limit: this._limit !== undefined ? this._limit : undefined
        };
    }

    public with(overrides: {pattern?: string; path?: string | undefined; glob?: string | undefined; ignoreCase?: boolean | undefined; literal?: boolean | undefined; context?: number | undefined; limit?: number | undefined}): ToolRequest_Grep {
        return new ToolRequest_Grep(
            'pattern' in overrides ? overrides.pattern! : this._pattern,
            'path' in overrides ? overrides.path! : this._path,
            'glob' in overrides ? overrides.glob! : this._glob,
            'ignoreCase' in overrides ? overrides.ignoreCase! : this._ignoreCase,
            'literal' in overrides ? overrides.literal! : this._literal,
            'context' in overrides ? overrides.context! : this._context,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {pattern: string; path: string | undefined; glob: string | undefined; ignoreCase: boolean | undefined; literal: boolean | undefined; context: number | undefined; limit: number | undefined}): ToolRequest_Grep {
        return new ToolRequest_Grep(
            obj.pattern,
            obj.path,
            obj.glob,
            obj.ignoreCase,
            obj.literal,
            obj.context,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Grep.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Grep.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Grep'
    public baboonTypeIdentifier() {
        return ToolRequest_Grep.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Grep.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Grep.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Grep.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Grep.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Grep_JsonCodec {
        return ToolRequest_Grep_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Grep_UEBACodec {
        return ToolRequest_Grep_UEBACodec.instance
    }
}

export class ToolRequest_Grep_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Grep): unknown {
        if (this !== ToolRequest_Grep_JsonCodec.lazyInstance.value) {
          return ToolRequest_Grep_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "pattern": value.pattern,
            "path": value.path === undefined ? null : value.path,
            "glob": value.glob === undefined ? null : value.glob,
            "ignoreCase": value.ignoreCase === undefined ? null : value.ignoreCase,
            "literal": value.literal === undefined ? null : value.literal,
            "context": value.context === undefined ? null : value.context,
            "limit": value.limit === undefined ? null : value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Grep {
        if (this !== ToolRequest_Grep_JsonCodec .lazyInstance.value) {
            return ToolRequest_Grep_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Grep (
            obj["pattern"] as string,
            obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] as string,
            obj["glob"] === undefined || obj["glob"] === null ? undefined : obj["glob"] === undefined || obj["glob"] === null ? undefined : obj["glob"] as string,
            obj["ignoreCase"] === undefined || obj["ignoreCase"] === null ? undefined : obj["ignoreCase"] === undefined || obj["ignoreCase"] === null ? undefined : obj["ignoreCase"] as boolean,
            obj["literal"] === undefined || obj["literal"] === null ? undefined : obj["literal"] === undefined || obj["literal"] === null ? undefined : obj["literal"] as boolean,
            obj["context"] === undefined || obj["context"] === null ? undefined : obj["context"] === undefined || obj["context"] === null ? undefined : obj["context"] as number,
            obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Grep_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Grep_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Grep'
    public baboonTypeIdentifier() {
        return ToolRequest_Grep_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Grep_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Grep_JsonCodec())
    public static get instance(): ToolRequest_Grep_JsonCodec {
        return ToolRequest_Grep_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Grep_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Grep, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Grep_UEBACodec.lazyInstance.value) {
            ToolRequest_Grep_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.pattern);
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
                if (value.path === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.path);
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
                if (value.glob === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.glob);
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
                if (value.ignoreCase === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.ignoreCase);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.literal === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.literal);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.context === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.context);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.limit === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.limit);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.pattern);
            if (value.path === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.path);
            }
            if (value.glob === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.glob);
            }
            if (value.ignoreCase === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.ignoreCase);
            }
            if (value.literal === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.literal);
            }
            if (value.context === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.context);
            }
            if (value.limit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.limit);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Grep {
        if (this !== ToolRequest_Grep_UEBACodec .lazyInstance.value) {
            return ToolRequest_Grep_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const pattern = BinTools.readString(reader);
        const path = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const glob = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const ignoreCase = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const literal = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const context = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const limit = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolRequest_Grep(
            pattern,
            path,
            glob,
            ignoreCase,
            literal,
            context,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Grep_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Grep_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Grep'
    public baboonTypeIdentifier() {
        return ToolRequest_Grep_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Grep_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Grep_UEBACodec())
    public static get instance(): ToolRequest_Grep_UEBACodec {
        return ToolRequest_Grep_UEBACodec.lazyInstance.value
    }
}

export class ToolRequest_Find implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Find' as const;
    private readonly _pattern: string;
    private readonly _path: string | undefined;
    private readonly _limit: number | undefined;

    constructor(pattern: string, path: string | undefined, limit: number | undefined) {
        this._pattern = pattern
        this._path = path
        this._limit = limit
    }

    public get pattern(): string {
        return this._pattern;
    }
    public get path(): string | undefined {
        return this._path;
    }
    public get limit(): number | undefined {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            pattern: this._pattern,
            path: this._path !== undefined ? this._path : undefined,
            limit: this._limit !== undefined ? this._limit : undefined
        };
    }

    public with(overrides: {pattern?: string; path?: string | undefined; limit?: number | undefined}): ToolRequest_Find {
        return new ToolRequest_Find(
            'pattern' in overrides ? overrides.pattern! : this._pattern,
            'path' in overrides ? overrides.path! : this._path,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {pattern: string; path: string | undefined; limit: number | undefined}): ToolRequest_Find {
        return new ToolRequest_Find(
            obj.pattern,
            obj.path,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Find.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Find.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Find'
    public baboonTypeIdentifier() {
        return ToolRequest_Find.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Find.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Find.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Find.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Find.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Find_JsonCodec {
        return ToolRequest_Find_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Find_UEBACodec {
        return ToolRequest_Find_UEBACodec.instance
    }
}

export class ToolRequest_Find_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Find): unknown {
        if (this !== ToolRequest_Find_JsonCodec.lazyInstance.value) {
          return ToolRequest_Find_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "pattern": value.pattern,
            "path": value.path === undefined ? null : value.path,
            "limit": value.limit === undefined ? null : value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Find {
        if (this !== ToolRequest_Find_JsonCodec .lazyInstance.value) {
            return ToolRequest_Find_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Find (
            obj["pattern"] as string,
            obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] as string,
            obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Find_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Find_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Find'
    public baboonTypeIdentifier() {
        return ToolRequest_Find_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Find_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Find_JsonCodec())
    public static get instance(): ToolRequest_Find_JsonCodec {
        return ToolRequest_Find_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Find_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Find, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Find_UEBACodec.lazyInstance.value) {
            ToolRequest_Find_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.pattern);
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
                if (value.path === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.path);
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
                if (value.limit === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.limit);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.pattern);
            if (value.path === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.path);
            }
            if (value.limit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.limit);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Find {
        if (this !== ToolRequest_Find_UEBACodec .lazyInstance.value) {
            return ToolRequest_Find_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const pattern = BinTools.readString(reader);
        const path = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolRequest_Find(
            pattern,
            path,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Find_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Find_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Find'
    public baboonTypeIdentifier() {
        return ToolRequest_Find_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Find_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Find_UEBACodec())
    public static get instance(): ToolRequest_Find_UEBACodec {
        return ToolRequest_Find_UEBACodec.lazyInstance.value
    }
}

export class ToolRequest_Ls implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'rites.tools/[rites.tools/:#ToolRequest]#Ls' as const;
    private readonly _path: string | undefined;
    private readonly _limit: number | undefined;

    constructor(path: string | undefined, limit: number | undefined) {
        this._path = path
        this._limit = limit
    }

    public get path(): string | undefined {
        return this._path;
    }
    public get limit(): number | undefined {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path !== undefined ? this._path : undefined,
            limit: this._limit !== undefined ? this._limit : undefined
        };
    }

    public with(overrides: {path?: string | undefined; limit?: number | undefined}): ToolRequest_Ls {
        return new ToolRequest_Ls(
            'path' in overrides ? overrides.path! : this._path,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {path: string | undefined; limit: number | undefined}): ToolRequest_Ls {
        return new ToolRequest_Ls(
            obj.path,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Ls.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Ls.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Ls'
    public baboonTypeIdentifier() {
        return ToolRequest_Ls.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolRequest_Ls.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolRequest_Ls.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolRequest_Ls.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Ls.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ToolRequest_Ls_JsonCodec {
        return ToolRequest_Ls_JsonCodec.instance
    }
    public static binCodec(): ToolRequest_Ls_UEBACodec {
        return ToolRequest_Ls_UEBACodec.instance
    }
}

export class ToolRequest_Ls_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Ls): unknown {
        if (this !== ToolRequest_Ls_JsonCodec.lazyInstance.value) {
          return ToolRequest_Ls_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path === undefined ? null : value.path,
            "limit": value.limit === undefined ? null : value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest_Ls {
        if (this !== ToolRequest_Ls_JsonCodec .lazyInstance.value) {
            return ToolRequest_Ls_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolRequest_Ls (
            obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] as string,
            obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] === undefined || obj["limit"] === null ? undefined : obj["limit"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Ls_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Ls_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Ls'
    public baboonTypeIdentifier() {
        return ToolRequest_Ls_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Ls_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Ls_JsonCodec())
    public static get instance(): ToolRequest_Ls_JsonCodec {
        return ToolRequest_Ls_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_Ls_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest_Ls, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_Ls_UEBACodec.lazyInstance.value) {
            ToolRequest_Ls_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.path === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.path);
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
                if (value.limit === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.limit);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            if (value.path === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.path);
            }
            if (value.limit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.limit);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest_Ls {
        if (this !== ToolRequest_Ls_UEBACodec .lazyInstance.value) {
            return ToolRequest_Ls_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        return new ToolRequest_Ls(
            path,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_Ls_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_Ls_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/[rites.tools/:#ToolRequest]#Ls'
    public baboonTypeIdentifier() {
        return ToolRequest_Ls_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_Ls_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_Ls_UEBACodec())
    public static get instance(): ToolRequest_Ls_UEBACodec {
        return ToolRequest_Ls_UEBACodec.lazyInstance.value
    }
}


export class ToolRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest): unknown {
        if (this !== ToolRequest_JsonCodec.lazyInstance.value) {
          return ToolRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ToolRequest_Read) {
                return { "Read": ToolRequest_Read_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolRequest_Bash) {
                return { "Bash": ToolRequest_Bash_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolRequest_Edit) {
                return { "Edit": ToolRequest_Edit_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolRequest_Write) {
                return { "Write": ToolRequest_Write_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolRequest_Grep) {
                return { "Grep": ToolRequest_Grep_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolRequest_Find) {
                return { "Find": ToolRequest_Find_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ToolRequest_Ls) {
                return { "Ls": ToolRequest_Ls_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolRequest {
        if (this !== ToolRequest_JsonCodec .lazyInstance.value) {
            return ToolRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Read": return ToolRequest_Read_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Bash": return ToolRequest_Bash_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Edit": return ToolRequest_Edit_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Write": return ToolRequest_Write_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Grep": return ToolRequest_Grep_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Find": return ToolRequest_Find_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Ls": return ToolRequest_Ls_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonTypeIdentifier() {
        return ToolRequest_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_JsonCodec())
    public static get instance(): ToolRequest_JsonCodec {
        return ToolRequest_JsonCodec.lazyInstance.value
    }
}

export class ToolRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolRequest, writer: BaboonBinWriter): void {
        if (this !== ToolRequest_UEBACodec.lazyInstance.value) {
            ToolRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ToolRequest_Read) {
                BinTools.writeByte(writer, 0);
                ToolRequest_Read_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolRequest_Bash) {
                BinTools.writeByte(writer, 1);
                ToolRequest_Bash_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolRequest_Edit) {
                BinTools.writeByte(writer, 2);
                ToolRequest_Edit_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolRequest_Write) {
                BinTools.writeByte(writer, 3);
                ToolRequest_Write_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolRequest_Grep) {
                BinTools.writeByte(writer, 4);
                ToolRequest_Grep_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolRequest_Find) {
                BinTools.writeByte(writer, 5);
                ToolRequest_Find_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ToolRequest_Ls) {
                BinTools.writeByte(writer, 6);
                ToolRequest_Ls_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolRequest {
        if (this !== ToolRequest_UEBACodec .lazyInstance.value) {
            return ToolRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ToolRequest_Read_UEBACodec.instance.decode(ctx, reader)
                case 1: return ToolRequest_Bash_UEBACodec.instance.decode(ctx, reader)
                case 2: return ToolRequest_Edit_UEBACodec.instance.decode(ctx, reader)
                case 3: return ToolRequest_Write_UEBACodec.instance.decode(ctx, reader)
                case 4: return ToolRequest_Grep_UEBACodec.instance.decode(ctx, reader)
                case 5: return ToolRequest_Find_UEBACodec.instance.decode(ctx, reader)
                case 6: return ToolRequest_Ls_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonTypeIdentifier() {
        return ToolRequest_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'rites.tools/:#ToolRequest'
    public baboonAdtTypeIdentifier() {
        return ToolRequest_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolRequest_UEBACodec())
    public static get instance(): ToolRequest_UEBACodec {
        return ToolRequest_UEBACodec.lazyInstance.value
    }
}