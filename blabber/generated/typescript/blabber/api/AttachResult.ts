import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Participant, Participant_JsonCodec, Participant_UEBACodec} from './Participant.js'
import {RoomInfo, RoomInfo_JsonCodec, RoomInfo_UEBACodec} from './RoomInfo.js'

export class AttachResult implements BaboonGeneratedLatest {
    private readonly _room: RoomInfo;
    private readonly _participant: Participant;
    private readonly _cursor: number;
    private readonly _roster: Array<Participant>;

    constructor(room: RoomInfo, participant: Participant, cursor: number, roster: Array<Participant>) {
        this._room = room
        this._participant = participant
        this._cursor = cursor
        this._roster = roster
    }

    public get room(): RoomInfo {
        return this._room;
    }
    public get participant(): Participant {
        return this._participant;
    }
    public get cursor(): number {
        return this._cursor;
    }
    public get roster(): Array<Participant> {
        return this._roster;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            participant: this._participant,
            cursor: this._cursor,
            roster: this._roster
        };
    }

    public with(overrides: {room?: RoomInfo; participant?: Participant; cursor?: number; roster?: Array<Participant>}): AttachResult {
        return new AttachResult(
            'room' in overrides ? overrides.room! : this._room,
            'participant' in overrides ? overrides.participant! : this._participant,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'roster' in overrides ? overrides.roster! : this._roster
        );
    }

    public static fromPlain(obj: {room: RoomInfo; participant: Participant; cursor: number; roster: Array<Participant>}): AttachResult {
        return new AttachResult(
            obj.room,
            obj.participant,
            obj.cursor,
            obj.roster
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AttachResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachResult'
    public baboonTypeIdentifier() {
        return AttachResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return AttachResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return AttachResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return AttachResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): AttachResult_JsonCodec {
        return AttachResult_JsonCodec.instance
    }
    public static binCodec(): AttachResult_UEBACodec {
        return AttachResult_UEBACodec.instance
    }
}

export class AttachResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AttachResult): unknown {
        if (this !== AttachResult_JsonCodec.lazyInstance.value) {
          return AttachResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": RoomInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.room),
            "participant": Participant_JsonCodec.instance.encode(BaboonCodecContext.Default, value.participant),
            "cursor": value.cursor,
            "roster": Array.from(value.roster).map(item => Participant_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AttachResult {
        if (this !== AttachResult_JsonCodec .lazyInstance.value) {
            return AttachResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AttachResult (
            RoomInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["room"]),
            Participant_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["participant"]),
            BaboonJsonDecode.i32(obj["cursor"]),
            (obj["roster"] as unknown[]).map(item => Participant_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AttachResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachResult'
    public baboonTypeIdentifier() {
        return AttachResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AttachResult_JsonCodec())
    public static get instance(): AttachResult_JsonCodec {
        return AttachResult_JsonCodec.lazyInstance.value
    }
}

export class AttachResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AttachResult, writer: BaboonBinWriter): void {
        if (this !== AttachResult_UEBACodec.lazyInstance.value) {
            AttachResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RoomInfo_UEBACodec.instance.encode(ctx, value.room, buffer);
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
                Participant_UEBACodec.instance.encode(ctx, value.participant, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.cursor);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.roster).length);
            for (const item of value.roster) {
                Participant_UEBACodec.instance.encode(ctx, item, buffer);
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
            RoomInfo_UEBACodec.instance.encode(ctx, value.room, writer);
            Participant_UEBACodec.instance.encode(ctx, value.participant, writer);
            BinTools.writeI32(writer, value.cursor);
            BinTools.writeI32(writer, Array.from(value.roster).length);
            for (const item of value.roster) {
                Participant_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AttachResult {
        if (this !== AttachResult_UEBACodec .lazyInstance.value) {
            return AttachResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = RoomInfo_UEBACodec.instance.decode(ctx, reader);
        const participant = Participant_UEBACodec.instance.decode(ctx, reader);
        const cursor = BinTools.readI32(reader);
        const roster = Array.from({ length: BinTools.readCount(reader) }, () => Participant_UEBACodec.instance.decode(ctx, reader));
        return new AttachResult(
            room,
            participant,
            cursor,
            roster,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AttachResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachResult'
    public baboonTypeIdentifier() {
        return AttachResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AttachResult_UEBACodec())
    public static get instance(): AttachResult_UEBACodec {
        return AttachResult_UEBACodec.lazyInstance.value
    }
}